"""Exercise the bridge with isolated T3 responses and no provider or system bus."""

import json
import subprocess
import tempfile
import unittest
from contextlib import AsyncExitStack, nullcontext
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock, patch

import awake

with patch.object(awake, "origin", return_value="http://127.0.0.1:12345"):
    import quick


class Capture(unittest.TestCase):
    def capture(
        self,
        owner,
        after=None,
        *,
        mode="JESUSOS_SIMULATOR",
        output="test",
        target="focused",
        switch_window=False,
    ):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            commands = {
                "hyprctl": """case "$*" in
                    "-j monitors") printf '[
                        {"name":"%s","id":0,"focused":true,"activeWorkspace":{"id":1}},
                        {"name":"DP-1","id":1,"focused":false,"activeWorkspace":{"id":2}}
                    ]' "$OUTPUT" ;;
                    "-j clients") printf '[
                        {"class":"editor","address":"%s","mapped":true,"monitor":0,"workspace":{"id":1},"focusHistoryID":0},
                        {"class":"dock","address":"0xbb","mapped":true,"monitor":1,"workspace":{"id":2},"focusHistoryID":1}
                    ]' "$(cat "$XDG_RUNTIME_DIR/window")" ;;
                    jesus-primary) cat "$XDG_RUNTIME_DIR/owner" ;;
                    *) exit 1 ;;
                esac""",
                "grim": """for file do :; done
                    echo "$NEXT_WINDOW" > "$XDG_RUNTIME_DIR/window"
                    test "$1" = -o && printf %s "$2" > "$file"
                """,
                "wl-paste": """touch "$XDG_RUNTIME_DIR/read"
                    echo "$AFTER" > "$XDG_RUNTIME_DIR/owner"
                    echo 'selected text'""",
            }
            for name, body in commands.items():
                script = root / name
                script.write_text("#!/bin/sh\n" + body)
                script.chmod(0o700)
            if owner is not None:
                (root / "owner").write_text(owner)
            (root / "window").write_text("0xaa")
            result = subprocess.run(
                [Path(__file__).parent / "package/jesus-t3", "capture", target],
                check=not switch_window,
                stdout=subprocess.PIPE,
                env={
                    "PATH": f"{root}:/usr/bin",
                    "HOME": directory,
                    "XDG_RUNTIME_DIR": directory,
                    "OUTPUT": output,
                    "NEXT_WINDOW": "0xcc" if switch_window else "0xaa",
                    **({mode: "1"} if mode else {}),
                    "AFTER": after or owner or "",
                },
            )
            if switch_window:
                self.assertEqual((root / "window").read_text().strip(), "0xcc")
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(result.stdout)
                self.assertFalse((root / "read").exists())
                self.assertFalse(list((root / "jesus-t3").glob("frame.*")))
                return
            context = json.loads(result.stdout)
            expected = output if target == "focused" else target
            self.assertEqual(context["output"], expected)
            self.assertEqual(context["app"], "dock" if expected == "DP-1" else "editor")
            self.assertEqual(Path(context["screen"]).read_text(), expected)
            return context["selection"], (root / "read").exists()

    def test_window_switch_during_capture_discards_frame_before_reading_selection(self):
        # The second window can belong to the same application.
        self.capture("0xaa:1", mode="JESUSOS_MOBILE", switch_window=True)

    def test_pinned_dock_after_focus_moves_to_phone(self):
        for owner in ("0xaa:1", "0xbb:1"):
            with self.subTest(owner=owner):
                self.assertEqual(
                    self.capture(
                        owner, mode="JESUSOS_MOBILE", output="DSI-1", target="DP-1"
                    ),
                    ("", False),
                )

    def test_missing_output_does_not_capture_the_focused_display(self):
        with self.assertRaises(subprocess.CalledProcessError):
            self.capture("0xaa:1", mode="JESUSOS_MOBILE", output="DSI-1", target="DP-2")

    def test_only_read_a_known_foreground_offer(self):
        self.assertEqual(self.capture("0xaa:1"), ("selected text\n", True))
        for owner in (None, "none", "0xaaa:1", "0xaa:"):
            with self.subTest(owner=owner):
                self.assertEqual(self.capture(owner), ("", False))

    def test_discard_replaced_offer_even_in_same_window(self):
        self.assertEqual(self.capture("0xaa:1", "0xaa:2"), ("", True))

    def test_mobile_requires_a_verified_offer(self):
        for owner in (None, "unknown request", "0xbb:1"):
            with self.subTest(owner=owner):
                self.assertEqual(
                    self.capture(owner, mode="JESUSOS_MOBILE"), ("", False)
                )
        self.assertEqual(
            self.capture("0xaa:1", mode="JESUSOS_MOBILE"), ("selected text\n", True)
        )
        self.assertEqual(
            self.capture("0xaa:1", "0xaa:2", mode="JESUSOS_MOBILE"), ("", True)
        )

    def test_phone_panel_and_ram_session_also_require_ownership(self):
        self.assertEqual(self.capture(None, mode=None, output="DSI-1"), ("", False))
        self.assertEqual(self.capture(None, mode="JESUSOS_RAM_SESSION"), ("", False))

    def test_desktop_keeps_primary_capture_without_an_owner_query(self):
        self.assertEqual(self.capture(None, mode=None), ("selected text\n", True))


class Bridge(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.events = []
        self.calls = []
        self.req = {
            "op": "turn",
            "text": "inspect",
            "shortcut": "corner",
            "project": "folder",
            "selection": "a selection",
        }
        self.project = {
            "id": "folder",
            "title": "Folder",
            "defaultModelSelection": None,
        }
        self.responses = {
            "orchestrator_capabilities": {
                "providers": [
                    {
                        "providerInstanceId": "p",
                        "models": [
                            {
                                "id": "small",
                                "options": [{"id": "effort", "values": ["low"]}],
                            }
                        ],
                    }
                ]
            },
            "t3_environment_links": {
                "links": [
                    {
                        "environmentId": "peer",
                        "status": "reachable",
                        "access": "approval-required",
                    }
                ]
            },
            "t3_project_list": {"projects": [self.project], "nextCursor": None},
            "t3_thread_launch": {"threadId": "thread", "runId": "run"},
            "t3_thread_read": {
                "thread": {"status": "completed"},
                "items": [
                    {"runId": "run", "type": "assistant_message", "text": "answer"}
                ],
            },
        }

    async def call_tool(self, name, args):
        self.calls.append((name, args))
        return SimpleNamespace(is_error=False, structured_content=self.responses[name])

    async def submit(self, prefs=None):
        with (
            patch.object(quick, "preferences", return_value=prefs or {}),
            patch.object(quick, "emit", side_effect=lambda **e: self.events.append(e)),
            patch.object(quick, "tag", return_value=True),
        ):
            async with AsyncExitStack() as stack:
                await quick.execute(self, self.req, stack)

    async def test_prompt_once_then_use_supported_effort(self):
        await self.submit({"corner": {"instanceId": "gone", "model": "old"}})
        choices = self.events[-1]["choices"]
        self.assertEqual(choices[-1]["options"], [{"id": "effort", "value": "low"}])
        self.assertNotIn("t3_thread_launch", dict(self.calls))
        await self.submit({"corner": choices[-1]})
        launch = dict(self.calls)["t3_thread_launch"]
        self.assertEqual(launch["modelSelection"], choices[-1])
        self.assertNotIn("environmentId", launch)
        self.assertNotIn("attachments", launch)
        self.assertIn("a selection", launch["message"])
        self.assertEqual(self.events[-1]["text"], "answer")

    async def test_project_default_and_pinned_destination(self):
        self.project["defaultModelSelection"] = {"model": "small", "instanceId": "p"}
        self.req.update(environment="peer", requestId="stable")
        await self.submit()
        launch = dict(self.calls)["t3_thread_launch"]
        self.assertNotIn("modelSelection", launch)
        self.assertEqual(
            (launch["environmentId"], launch["projectId"], launch["clientRequestId"]),
            ("peer", "folder", "stable"),
        )

    async def test_missing_file_pairing_never_sends(self):
        self.req.update(environment="peer", screen="frame.jpg")
        before = self.req.copy()
        await self.submit({"corner": {"instanceId": "p", "model": "small"}})
        self.assertIn("error", self.events[-1])
        self.assertEqual(self.req, before)
        self.assertNotIn("t3_thread_launch", dict(self.calls))

    async def test_transfer_failure_preserves_request(self):
        self.req.update(environment="peer", screen="frame.jpg", requestId="stable")
        before = self.req.copy()
        with (
            patch.object(quick, "remote_http", side_effect=OSError("offline")),
            self.assertRaises(OSError),
        ):
            await self.submit(
                {
                    "corner": {"instanceId": "p", "model": "small"},
                    "link:peer": {"url": "https://peer"},
                }
            )
        self.assertEqual(self.req, before)
        self.assertNotIn("t3_thread_launch", dict(self.calls))

    async def test_wake_does_not_resend(self):
        self.req.update(op="resume", environment="peer", thread="thread", run="run")
        await self.submit()
        self.assertEqual(
            [name for name, _ in self.calls], ["t3_environment_links", "t3_thread_read"]
        )
        self.assertEqual(self.events[-1]["text"], "answer")

    def test_sleep_block_is_held_only_during_local_activity(self):
        http = Mock()
        http.get.return_value.raise_for_status.return_value.json.side_effect = [
            {"threads": []},
            {"threads": [{"status": "running"}]},
            {"threads": [{"status": "waiting", "pendingRuntimeRequest": True}]},
        ]
        with (
            patch.object(awake, "origin", return_value="http://127.0.0.1:12345"),
            patch.object(awake.httpx2, "Client", return_value=nullcontext(http)),
            patch.object(
                awake.subprocess,
                "check_output",
                return_value=b'{"token":"fixture","sessionId":"test"}',
            ),
            patch.object(awake.subprocess, "run"),
            patch.object(awake.subprocess, "Popen") as launch,
            patch.object(awake.time, "monotonic", side_effect=[0, 1, 2, 3, 4000]),
            patch.object(awake.time, "sleep"),
        ):
            awake.monitor()
        launch.assert_called_once()
        self.assertIn("--what=sleep", launch.call_args.args[0])
        self.assertIn("--mode=block", launch.call_args.args[0])
        launch.return_value.communicate.assert_called_once()


if __name__ == "__main__":
    unittest.main()
