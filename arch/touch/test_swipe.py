import io
import json
import subprocess
import unittest
from unittest.mock import patch

from swipe import (
    BTN_TOUCH,
    EV_ABS,
    EV_KEY,
    EV_SYN,
    EVENT,
    SLOT,
    SYN_DROPPED,
    SYN_REPORT,
    TRACKING_ID,
    X,
    Y,
    forward,
    main,
    panel_transform,
)


def event(kind, code, value=0):
    return EVENT.pack(1, 0, kind, code, value)


def frame(slot, *changes):
    return (
        event(EV_ABS, SLOT, slot)
        + b"".join(event(EV_ABS, *change) for change in changes)
        + event(EV_SYN, SYN_REPORT)
    )


def press(slot):
    return frame(slot, (TRACKING_ID, slot + 10), (X, 400 + slot * 200), (Y, 1200))


def move(slot, dx, dy):
    return frame(slot, (X, 400 + slot * 200 + dx), (Y, 1200 + dy))


def lift(slot):
    return frame(slot, (TRACKING_ID, -1))


def gesture(dx, dy):
    return press(0) + press(1) + move(0, dx, dy) + move(1, dx, dy) + lift(1) + lift(0)


class SwipeTest(unittest.TestCase):
    def actions(self, records, rotation=0):
        with (
            patch("swipe.panel_transform", return_value=rotation),
            patch("swipe.subprocess.run") as send,
        ):
            forward(io.BytesIO(records))
        return [call.args[0][-1] for call in send.call_args_list]

    def test_one_action_per_swipe(self):
        self.assertEqual(
            self.actions(
                gesture(0, -350) + gesture(-250, 10) + gesture(300, 0) + gesture(0, 220)
            ),
            ["up", "left", "right", "down"],
        )

    def test_raw_axes_follow_the_panel(self):
        # Raw up, right, down, left. In either landscape orientation raw
        # down must navigate, never close the current window.
        records = (
            gesture(0, -144) + gesture(144, 0) + gesture(0, 144) + gesture(-144, 0)
        )
        for rotation, expected in (
            (0, ["up", "right", "down", "left"]),
            (1, ["right", "down", "left", "up"]),
            (2, ["down", "left", "up", "right"]),
            (3, ["left", "up", "right", "down"]),
        ):
            with self.subTest(rotation=rotation):
                self.assertEqual(self.actions(records, rotation), expected)

    def test_first_lift_uses_net_travel_after_reversal(self):
        start = press(0) + press(1) + move(0, 300, 0) + move(1, 300, 0)
        for dx, expected in [(0, []), (100, []), (-300, ["up"])]:
            records = start + move(0, dx, 0) + move(1, dx, 0) + lift(0) + lift(1)
            self.assertEqual(self.actions(records, 1), expected)

    def test_rotation_during_contact_or_failed_lookup_skips_the_swipe(self):
        with (
            patch("swipe.panel_transform", side_effect=[0, 1, None, 1, None, 3, 3]),
            patch("swipe.subprocess.run") as send,
        ):
            forward(io.BytesIO(gesture(0, 300) * 4))
        self.assertEqual([call.args[0][-1] for call in send.call_args_list], ["right"])

    def test_only_the_internal_panel_can_supply_rotation(self):
        other = {"name": "DP-1", "focused": True, "transform": 0}
        panel = {"name": "DSI-1", "transform": 3}
        with patch("swipe.subprocess.run") as query:
            query.return_value.stdout = json.dumps([other, panel])
            self.assertEqual(panel_transform(), 3)
            self.assertEqual(query.call_args.args[0], ["hyprctl", "-j", "monitors"])
            for monitors in (
                {},
                [other],
                [panel, panel],
                [dict(panel, disabled=True)],
                [{"name": "DSI-1"}],
                *[[dict(panel, transform=t)] for t in (-1, 4, 7, None, True, "3")],
            ):
                query.return_value.stdout = json.dumps(monitors)
                self.assertIsNone(panel_transform())
            query.return_value.stdout = "not JSON"
            self.assertIsNone(panel_transform())
            for error in (
                FileNotFoundError(),
                subprocess.CalledProcessError(1, "hyprctl"),
                subprocess.TimeoutExpired("hyprctl", 0.25),
            ):
                query.side_effect = error
                self.assertIsNone(panel_transform())

    def test_long_swipe_and_partial_retouch(self):
        drag = b"".join(move(i, dx, 0) for dx in range(0, 700, 5) for i in (0, 1))
        self.assertEqual(
            self.actions(
                press(0)
                + press(1)
                + drag
                + lift(0)
                + press(0)
                + drag
                + lift(0)
                + lift(1)
            ),
            ["right"],
        )

    def test_reject_scroll_corner_pinch_diagonal_short_and_extra_finger(self):
        for records in (
            press(0) + move(0, 0, -350) + lift(0),
            press(0) + move(0, 200, -250) + lift(0),
            press(0)
            + press(1)
            + move(0, -300, 0)
            + move(1, 300, 0)
            + lift(0)
            + lift(1),
            gesture(200, 200),
            gesture(70, 0),
            press(0)
            + press(1)
            + press(2)
            + lift(2)
            + move(0, 0, 300)
            + move(1, 0, 300)
            + lift(0)
            + lift(1),
        ):
            self.assertEqual(self.actions(records), [])

    def test_dropped_events_cancel_until_release(self):
        lost = (
            press(0)
            + press(1)
            + move(0, 0, 300)
            + move(1, 0, 300)
            + event(EV_SYN, SYN_DROPPED)
        )
        self.assertEqual(
            self.actions(
                lost + lift(1) + event(EV_KEY, BTN_TOUCH, 0) + gesture(0, -300)
            ),
            ["up"],
        )

    def test_no_retry_on_uncertain_close(self):
        with (
            patch("swipe.panel_transform", return_value=0),
            patch(
                "swipe.subprocess.run", side_effect=subprocess.TimeoutExpired("ipc", 1)
            ) as send,
        ):
            forward(io.BytesIO(gesture(0, 300)))
            send.assert_called_once_with(
                [
                    "quickshell",
                    "ipc",
                    "-p",
                    "/usr/lib/jesusos/shell.qml",
                    "call",
                    "mobile",
                    "swipe",
                    "down",
                ],
                timeout=1,
                check=False,
            )

    def test_inactive_outside_mobile(self):
        with (
            patch.dict("os.environ", {"JESUSOS_MOBILE": "0"}),
            patch("swipe.Path.glob") as devices,
        ):
            main()
            devices.assert_not_called()


if __name__ == "__main__":
    unittest.main()
