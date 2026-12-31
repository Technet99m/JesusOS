"""Follow local T3 runs. Only inhibit sleep, never locking or display power."""

import json
import os
import re
import subprocess
import time
from pathlib import Path

import httpx2


def origin():
    data = Path(os.getenv("T3CODE_HOME", Path.home() / ".t3")) / "userdata"
    url = json.loads((data / "server-runtime.json").read_text())["origin"]
    if not re.fullmatch(r"http://127\.0\.0\.1:[0-9]+", url):
        raise ValueError("Expected T3 Desktop on loopback")
    return url


def busy(threads):
    return any(
        t["status"] in ("queued", "preparing", "running", "starting")
        and not t.get("pendingRuntimeRequest")
        for t in threads
    )


def monitor():
    url = origin()
    session = json.loads(
        subprocess.check_output(
            [
                "t3",
                "auth",
                "session",
                "issue",
                "--scope",
                "orchestration:read",
                "--ttl",
                "1h",
                "--json",
            ]
        )
    )
    hold = None
    try:
        headers = {
            "Authorization": "Bearer " + session["token"],
            "x-t3-orchestration-protocol": "2",
        }
        with httpx2.Client(base_url=url, trust_env=False, headers=headers) as http:
            until = time.monotonic() + 3500
            while time.monotonic() < until:
                threads = (
                    http.get("/api/orchestration/shell")
                    .raise_for_status()
                    .json()["threads"]
                )
                if busy(threads):
                    if not hold or hold.poll() is not None:
                        hold = subprocess.Popen(
                            [
                                "systemd-inhibit",
                                "--what=sleep",
                                "--mode=block",
                                "--who=JesusOS",
                                "--why=Local T3 task",
                                "cat",
                            ],
                            stdin=subprocess.PIPE,
                        )
                elif hold:
                    hold.communicate()
                    hold = None
                time.sleep(2 if hold else 5)
    finally:
        if hold:
            hold.communicate()
        subprocess.run(
            ["t3", "auth", "session", "revoke", session["sessionId"]],
            check=False,
            stdout=subprocess.DEVNULL,
        )


if __name__ == "__main__":
    while True:
        try:
            monitor()
        except (OSError, ValueError, httpx2.HTTPError, subprocess.SubprocessError):
            time.sleep(5)
