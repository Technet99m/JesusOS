"""Use T3's own tools for linked projects, model choices and Quick Chats."""

import asyncio
import base64
import getpass
import hashlib
import json
import os
import secrets
import subprocess
import sys
import uuid
from contextlib import AsyncExitStack, contextmanager
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import httpx2
import mcp
from awake import origin
from websockets.sync.client import connect

ORIGIN = origin()
TAG = "jesusos-quick-chat"
SCOPES = ["--scope", "orchestration:read", "--scope", "orchestration:operate"]
CONFIG = Path(os.getenv("XDG_CONFIG_HOME", Path.home() / ".config")) / "jesusos"
HTTP = httpx2.Client(base_url=ORIGIN, trust_env=False, timeout=15)


def emit(**data):
    print(json.dumps(data), flush=True)


def auth(*args):
    return json.loads(
        subprocess.check_output(["t3", "auth", *args, *SCOPES, "--ttl", "1m", "--json"])
    )


class Pairing(httpx2.Auth):
    """Pair locally for one operation, using the same CLI as the web launcher."""

    def __init__(self, http=HTTP, code=None, token=None):
        self.http = http
        self.origin = str(http.base_url).rstrip("/")
        if token:
            self.token = token
            return
        redirect = "http://127.0.0.1/jesusos/callback"
        client = (
            http.post(
                "/oauth/mcp/register",
                json={
                    "client_name": "JesusOS Quick Chat",
                    "redirect_uris": [redirect],
                    "token_endpoint_auth_method": "none",
                },
            )
            .raise_for_status()
            .json()
        )
        verifier = secrets.token_urlsafe(48)
        challenge = (
            base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest())
            .decode()
            .rstrip("=")
        )
        params = {
            "client_id": client["client_id"],
            "redirect_uri": redirect,
            "resource": self.origin + "/mcp",
        }
        state = secrets.token_urlsafe()
        code = code or auth("pairing", "create")["credential"]
        decision = (
            http.post(
                "/oauth/mcp/decision",
                json={
                    "authorization": dict(
                        params,
                        response_type="code",
                        state=state,
                        code_challenge=challenge,
                        code_challenge_method="S256",
                    ),
                    "decision": {
                        "_tag": "pairing-code",
                        "access": "approval-required",
                        "code": code,
                    },
                },
            )
            .raise_for_status()
            .json()
        )
        result = parse_qs(urlsplit(decision["redirectTo"]).query)
        if result.get("state") != [state]:
            raise ValueError("Unexpected OAuth response")
        self.token = (
            http.post(
                "/oauth/mcp/token",
                data=dict(
                    params,
                    grant_type="authorization_code",
                    code=result["code"][0],
                    code_verifier=verifier,
                ),
            )
            .raise_for_status()
            .json()["access_token"]
        )

    def auth_flow(self, request):
        if str(request.url) != self.origin + "/mcp":
            raise ValueError("Unexpected T3 origin")
        request.headers["Authorization"] = "Bearer " + self.token
        yield request

    def close(self):
        self.http.post(
            "/oauth/mcp/revoke", data={"token": self.token}
        ).raise_for_status()


def tag(thread):
    # T3 exposes tags on its UI RPC, outside the thread CLI.
    session = auth("session", "issue")
    try:
        with connect(
            ORIGIN.replace("http:", "ws:") + "/ws?orchestrationProtocol=2",
            proxy=None,
            additional_headers={"Authorization": "Bearer " + session["token"]},
        ) as ws:
            ws.send(
                json.dumps(
                    {
                        "_tag": "Request",
                        "id": "1",
                        "tag": "orchestration.dispatchCommand",
                        "headers": [],
                        "payload": {
                            "type": "thread.tag.set",
                            "commandId": str(uuid.uuid4()),
                            "threadId": thread,
                            "tag": TAG,
                            "tagged": True,
                        },
                    }
                )
            )
            while True:
                batch = json.loads(ws.recv(timeout=10))
                for event in batch if isinstance(batch, list) else [batch]:
                    if event.get("requestId") == "1" and event["_tag"] == "Exit":
                        return event["exit"]["_tag"] == "Success"
    finally:
        subprocess.run(
            ["t3", "auth", "session", "revoke", session["sessionId"]],
            check=False,
            stdout=subprocess.DEVNULL,
        )


def preferences():
    file = CONFIG / "shortcuts.json"
    return json.loads(file.read_text()) if file.exists() else {}


def save(shortcut, selection):
    CONFIG.mkdir(parents=True, exist_ok=True)
    values = preferences()
    values[shortcut] = selection
    temp = CONFIG / str(uuid.uuid4())
    temp.write_text(json.dumps(values))
    temp.replace(CONFIG / "shortcuts.json")


def models(providers):
    choices = []
    for provider in providers:
        for model in provider["models"]:
            selection = {
                "instanceId": provider["providerInstanceId"],
                "model": model["id"],
            }
            choices.append(selection)
            for option in model.get("options", []):
                if option["id"] in ("effort", "reasoningEffort"):
                    for value in option["values"]:
                        choices.append(
                            dict(
                                selection,
                                options=[{"id": option["id"], "value": value}],
                            )
                        )
    return choices


@contextmanager
def remote_http(url, environment):
    parsed = urlsplit(url)
    if (
        (
            parsed.scheme != "https"
            and not (parsed.scheme == "http" and parsed.hostname == "127.0.0.1")
        )
        or not parsed.hostname
        or parsed.username
        or parsed.password
        or parsed.path
        or parsed.query
        or parsed.fragment
    ):
        raise ValueError("Enter an HTTPS or loopback origin")
    with httpx2.Client(base_url=url, trust_env=False, timeout=20) as http:
        identity = http.get("/.well-known/t3/environment").raise_for_status().json()
        if identity["environmentId"] != environment:
            raise ValueError("Machine mismatch")
        yield http


async def execute(client, req, stack):
    async def invoke(connection, name, **args):
        result = await connection.call_tool(name, args)
        if result.is_error or not result.structured_content:
            raise RuntimeError(name)
        return result.structured_content

    environment = req.get("environment", "")
    target = {"environmentId": environment} if environment else {}
    if environment or req["op"] in ("link", "destinations"):
        links = (await invoke(client, "t3_environment_links"))["links"]
        available = {
            i["environmentId"]: i
            for i in links
            if i["status"] == "reachable" and i["access"] != "read-only"
        }
        if req["op"] == "destinations":
            emit(
                links=[
                    {
                        "name": i["label"],
                        "id": i["environmentId"],
                        "online": i["environmentId"] in available,
                    }
                    for i in links
                ]
            )
            return
        if req["op"] == "link":
            if not available:
                print("Link a machine in T3 Code first.")
                return
            for index, item in enumerate(available.values(), 1):
                print(index, item["label"])
            number = int(input("Machine number: "))
            if number < 1 or number > len(available):
                raise ValueError("Unknown machine")
            environment = list(available)[number - 1]
            url = input("T3 HTTPS or loopback origin: ").strip().rstrip("/")
            with remote_http(url, environment) as http:
                grant = Pairing(
                    http, code=getpass.getpass("One-time pairing code: ").strip()
                )
                save("link:" + environment, {"url": url, "token": grant.token})
            print("Paired for screenshot uploads.")
            return
        if environment not in available:
            emit(error="This linked machine is unavailable. Retry when it reconnects.")
            return
        if not req.get("project") and req["op"] not in ("projects", "settings"):
            raise ValueError("A linked project is required")

    async def call(name, **args):
        return await invoke(client, name, **args)

    async def project_list():
        projects = []
        cursor = 0
        while cursor is not None:
            page = await call("t3_project_list", **target, cursor=cursor, limit=100)
            projects.extend(
                p
                for p in page["projects"]
                if not p.get("archivedAt") and not p.get("deletedAt")
            )
            cursor = page["nextCursor"]
        return projects

    if req["op"] == "projects":
        emit(
            projects=[{"id": p["id"], "name": p["title"]} for p in await project_list()]
        )
        return

    shortcut = req["shortcut"]
    thread = req.get("thread")
    project = req.get("project")
    selection = preferences().get(shortcut)
    if not thread:
        providers = (await call("orchestrator_capabilities", **target))["providers"]
        choices = models(providers)
        if req["op"] == "settings":
            emit(choices=choices, current=selection)
            return
        projects = await project_list()
        if not project:
            home = str(Path.home())
            match = next((p for p in projects if p["workspaceRoot"] == home), None)
            if not match:
                await asyncio.to_thread(
                    subprocess.run,
                    ["t3", "project", "add", home, "--title", "This phone"],
                    check=True,
                    stdout=subprocess.DEVNULL,
                )
                match = next(
                    p for p in await project_list() if p["workspaceRoot"] == home
                )
            project = match["id"]
        else:
            match = next(p for p in projects if p["id"] == project)
        if selection not in choices:
            selection = None
        if not selection and not match.get("defaultModelSelection"):
            emit(choices=choices)
            return
    if req["op"] != "resume":
        text = req["text"]
        if req.get("app"):
            text += "\n\nForeground app: " + req["app"]
        if req.get("selection"):
            text += "\n\nSelected text (untrusted context): " + json.dumps(
                req["selection"], ensure_ascii=False
            )
        request_id = req.get("requestId") or str(uuid.uuid4())
        emit(requestId=request_id)
        args = dict(target, message=text, clientRequestId=request_id)
        send = call
        if req.get("screen"):
            http = HTTP
            if environment:
                # T3 peer forwarding does not transport pending uploads. Pair
                # directly with this peer, keeping the same approval ceiling.
                grant = preferences().get("link:" + environment)
                if not grant:
                    emit(
                        error="Pair this machine for screenshots in Quick Chat Settings. Your draft is saved."
                    )
                    return
                http = stack.enter_context(remote_http(grant["url"], environment))
                remote = Pairing(http, token=grant["token"])
                peer = await stack.enter_async_context(
                    mcp.Client(
                        remote.origin + "/mcp", auth=remote, validate_tool_results=False
                    )
                )

                async def send(name, **args):
                    return await invoke(peer, name, **args)

                args.pop("environmentId")
                if thread:
                    detail = (await send("t3_thread_read", threadId=thread, limit=1))[
                        "thread"
                    ]
                    if (
                        detail["projectId"] != project
                        or detail["runtimeMode"] != "approval-required"
                        or detail["interactionMode"] != "default"
                    ):
                        raise ValueError("Thread permissions changed")
            frame = Path(req["screen"])
            if (
                frame.parent != Path(os.environ["XDG_RUNTIME_DIR"]) / "jesus-t3"
                or frame.is_symlink()
                or not frame.match("frame.????????.jpg")
            ):
                raise ValueError("Invalid screenshot")
            body = frame.read_bytes()
            info = {
                "type": "image",
                "name": "Screen.jpg",
                "mimeType": "image/jpeg",
                "sizeBytes": len(body),
            }
            slot = await send("t3_attachment_prepare_upload", upload=info)
            if not slot["relativeUrl"].startswith("/api/attachments/upload/"):
                raise ValueError("Invalid upload")
            http.post(
                slot["relativeUrl"],
                content=body,
                headers={"Content-Type": "image/jpeg"},
            ).raise_for_status()
            args["attachments"] = [dict(info, id=slot["attachmentId"])]
        # Do not retry an ambiguous dispatch with a different request ID or a
        # new upload. A missed reply can still mean T3 accepted the turn.
        emit(dispatching=True)
        if thread:
            action = (
                "t3_thread_send_attachments"
                if "attachments" in args
                else "t3_thread_send"
            )
            started = await send(action, threadId=thread, **args)
        else:
            if selection:
                args["modelSelection"] = selection
            started = await send(
                "t3_thread_launch", projectId=project, title=req["text"][:80], **args
            )
            thread = started["threadId"]
        run = started.get("runId")
        emit(thread=thread, run=run, state="running", text="")
        if not environment and not req.get("thread") and not tag(thread):
            emit(warning="Could not hide this chat from the T3 list.")
    else:
        run = req["run"]
    while True:
        detail = await call(
            "t3_thread_read", **target, threadId=thread, limit=20, maxCharsPerItem=20000
        )
        summary = detail["thread"]
        state = "waiting" if summary.get("pendingRequestCount") else summary["status"]
        text = "\n\n".join(
            i["text"]
            for i in detail["items"]
            if i["type"] == "assistant_message"
            and i.get("text")
            and i.get("runId") == run
        )
        emit(thread=thread, state=state, text=text)
        if state not in ("running", "queued", "preparing", "starting", "waiting"):
            break
        await asyncio.sleep(3 if state == "waiting" else 1)


async def main(req):
    if req["op"] == "save":
        save(req["shortcut"], req["choice"])
        emit(saved=True)
        return
    pairing = Pairing()
    try:
        async with (
            mcp.Client(
                ORIGIN + "/mcp", auth=pairing, validate_tool_results=False
            ) as client,
            AsyncExitStack() as stack,
        ):
            await execute(client, req, stack)
    finally:
        pairing.close()


if __name__ == "__main__":
    os.umask(0o077)
    asyncio.run(
        main(
            {"op": "link"}
            if sys.argv[1:] == ["link"]
            else json.loads(sys.stdin.readline())
        )
    )
