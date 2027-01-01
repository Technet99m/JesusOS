"""Observe the OnePlus panel without grabbing input or emitting virtual keys."""

import json
import os
import struct
import subprocess
from pathlib import Path

EVENT = struct.Struct("llHHi")
EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
SYN_REPORT, SYN_DROPPED = 0, 3
BTN_TOUCH = 0x14A
SLOT, X, Y, TRACKING_ID = 0x2F, 0x35, 0x36, 0x39
# Raw portrait pixels on the 1440-wide panel, independent of compositor scale.
MIN_TRAVEL = 144
# Hyprland touch transform 1 maps (dx, dy) to (-dy, dx). Omarchy
# rotates the touchscreen and its panel together in clockwise quarter turns.
DIRECTIONS = ("up", "right", "down", "left")


def panel_transform():
    try:
        result = subprocess.run(
            ["hyprctl", "-j", "monitors"],
            capture_output=True,
            timeout=0.25,
            check=True,
        )
        monitors = json.loads(result.stdout)
    except (OSError, subprocess.SubprocessError, ValueError):
        return None
    if not isinstance(monitors, list):
        return None
    panels = [m for m in monitors if isinstance(m, dict) and m.get("name") == "DSI-1"]
    if len(panels) != 1 or panels[0].get("disabled"):
        return None
    transform = panels[0].get("transform")
    return transform if type(transform) is int and 0 <= transform <= 3 else None


def direction(dx, dy):
    if abs(dx) >= max(MIN_TRAVEL, 2 * abs(dy)):
        return "right" if dx > 0 else "left"
    if abs(dy) >= max(MIN_TRAVEL, 2 * abs(dx)):
        return "down" if dy > 0 else "up"
    return None


class Swipe:
    def __init__(self):
        self.slot = 0
        # Type B may omit unchanged axes, including when reusing a slot.
        self.positions = {}
        self.active = set()
        self.starts = {}
        self.cancelled = False
        self.dropped = False

    def feed(self, kind, code, value):
        if kind == EV_SYN and code == SYN_DROPPED:
            self.dropped = True
        if self.dropped:
            if kind == EV_KEY and code == BTN_TOUCH and value == 0:
                self.__init__()
            return None
        if kind == EV_ABS:
            if code == SLOT:
                self.slot = value
            elif code == TRACKING_ID:
                if value < 0:
                    self.active.discard(self.slot)
                else:
                    if self.slot in self.active or self.starts:
                        self.cancelled = True
                    self.active.add(self.slot)
            elif code in (X, Y):
                self.positions.setdefault(self.slot, {})[code] = value
            return None
        if kind != EV_SYN or code != SYN_REPORT:
            return None

        # Commit at the first lift. Repeated motion cannot skip windows, and
        # adding a third contact at any point invalidates the whole gesture.
        action = None
        if len(self.active) > 2:
            self.cancelled = True
        if not self.cancelled and self.starts and len(self.active) < 2:
            directions = {
                direction(self.positions[i][X] - x, self.positions[i][Y] - y)
                for i, (x, y) in self.starts.items()
            }
            if len(directions) == 1:
                action = directions.pop()
            self.cancelled = True
        if not self.cancelled and len(self.active) == 2 and not self.starts:
            for i in self.active:
                pos = self.positions.get(i, {})
                if X not in pos or Y not in pos:
                    self.cancelled = True
                    break
                self.starts[i] = (pos[X], pos[Y])
        if not self.active:
            self.starts.clear()
            self.cancelled = False
        return action


def forward(stream):
    swipe = Swipe()
    rotation = None
    for record in iter(lambda: stream.read(EVENT.size), b""):
        _, _, kind, code, value = EVENT.unpack(record)
        tracking = bool(swipe.starts)
        action = swipe.feed(kind, code, value)
        if not tracking and swipe.starts:
            rotation = panel_transform()
        # A sideways swipe can mean close in another orientation. Never
        # guess when the panel is missing or rotated during the gesture.
        if action and rotation is not None and panel_transform() == rotation:
            action = DIRECTIONS[(DIRECTIONS.index(action) + rotation) % 4]
            try:
                subprocess.run(
                    [
                        "quickshell",
                        "ipc",
                        "-p",
                        "/usr/lib/jesusos/shell.qml",
                        "call",
                        "mobile",
                        "swipe",
                        action,
                    ],
                    timeout=1,
                    check=False,
                )
            except subprocess.TimeoutExpired:
                # Never retry a close or a navigation whose result is unknown.
                pass


def main():
    if os.getenv("JESUSOS_MOBILE") != "1":
        return
    for event in Path("/sys/class/input").glob("event*"):
        if (event / "device/name").read_text().strip() == "s6sy761":
            with (Path("/dev/input") / event.name).open("rb", buffering=0) as stream:
                forward(stream)
            return
    raise SystemExit("Waiting for the s6sy761 touchscreen")


if __name__ == "__main__":
    main()
