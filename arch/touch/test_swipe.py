import io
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
    def actions(self, records):
        with patch("swipe.subprocess.run") as send:
            forward(io.BytesIO(records))
        return [call.args[0][-1] for call in send.call_args_list]

    def test_one_action_per_swipe(self):
        self.assertEqual(
            self.actions(
                gesture(0, -350) + gesture(-250, 10) + gesture(300, 0) + gesture(0, 220)
            ),
            ["up", "left", "right", "down"],
        )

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
        with patch(
            "swipe.subprocess.run", side_effect=subprocess.TimeoutExpired("ipc", 1)
        ) as send:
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
