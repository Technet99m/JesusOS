"""Exercise the bridge with isolated T3 responses and no provider or system bus."""

import unittest
from contextlib import AsyncExitStack, nullcontext
from types import SimpleNamespace
from unittest.mock import Mock, patch

import awake

with patch.object(awake, "origin", return_value="http://127.0.0.1:12345"):
    import quick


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
