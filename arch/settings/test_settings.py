"""Run the shipped settings against fake tools, with no device, bus or network."""

import json
import os
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
PACKAGE = HERE.parent / "package"
CACHE = Path(os.getenv("XDG_CACHE_HOME", Path.home() / ".cache"))
DEPS = CACHE / "jesusos-simulator/current"
TOOLS = [
    "brightnessctl",
    "wpctl",
    "nmcli",
    "rfkill",
    "powerprofilesctl",
    "systemd-inhibit",
]
DEFAULTS = {
    "brightness": "40",
    "torch": "0",
    "volume": "0.30",
    "muted": "",
    "mic": "",
    "wifi": "enabled",
    "bluetooth": "blocked unblocked",
    "profile": "balanced",
}


@unittest.skipUnless(
    (DEPS / "bin/quickshell").exists() and shutil.which("bwrap"),
    "needs arch/simulator/prepare and bwrap",
)
class Settings(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="jos-settings.")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for name in ("bin", "fake", "home", "run", "shell", "power/battery"):
            (self.root / name).mkdir(parents=True)
        for name, value in DEFAULTS.items():
            (self.root / "fake" / name).write_text(value + "\n")
        for name, value in {
            "type": "Battery",
            "capacity": 64,
            "status": "Charging",
        }.items():
            (self.root / "power/battery" / name).write_text(f"{value}\n")
        for name in ("sh", "cat", "sleep", "timeout"):
            (self.root / "bin" / name).symlink_to(f"/usr/bin/{name}")
        for file in PACKAGE.glob("*.qml"):
            if file.name.startswith(("Settings", "ControlPanel", "DeviceControls")):
                shutil.copy(file, self.root / "shell")
        for name in ("ClockButton.qml", "MobileTheme.qml", "Tint.js"):
            shutil.copy(PACKAGE / name, self.root / "shell")
        shutil.copy(HERE / "shell.qml", self.root / "shell")
        self.shell = None
        self.addCleanup(self.stop)

    def install(self, *tools):
        for name in tools:
            shutil.copy(HERE / "fake", self.root / "bin" / name)

    def start(self, simulated=False):
        root = self.root
        command = [
            *[
                "bwrap",
                "--unshare-all",
                "--die-with-parent",
                "--new-session",
                "--clearenv",
            ],
            *[
                "--ro-bind",
                "/usr",
                "/usr",
                "--symlink",
                "usr/lib",
                "/lib",
                "--symlink",
                "usr/lib",
                "/lib64",
            ],
            *[
                "--ro-bind",
                "/etc/fonts",
                "/etc/fonts",
                "--dev",
                "/dev",
                "--proc",
                "/proc",
                "--tmpfs",
                "/tmp",
            ],
            *("--ro-bind", DEPS, "/deps", "--ro-bind", root / "shell", "/shell"),
            *("--ro-bind", root / "bin", "/bin", "--bind", root / "fake", "/fake"),
            *("--bind", root / "home", "/home", "--bind", root / "run", "/run"),
            *("--ro-bind", root / "power", "/sys/class/power_supply"),
            *[
                "--setenv",
                "PATH",
                "/bin",
                "--setenv",
                "HOME",
                "/home",
                "--setenv",
                "FAKE",
                "/fake",
            ],
            *["--setenv", "XDG_RUNTIME_DIR", "/run", "--setenv", "LANG", "C.UTF-8"],
            *[
                "--setenv",
                "LD_LIBRARY_PATH",
                "/deps/lib",
                "--setenv",
                "QT_QUICK_BACKEND",
                "software",
            ],
            *["--setenv", "QT_QPA_PLATFORM", "offscreen"],
        ]
        if simulated:
            command += ["--setenv", "JESUSOS_SIMULATOR", "1"]
        # IPC finds the shell by process id, so its client runs in the same sandbox.
        script = """/deps/bin/quickshell -p /shell/shell.qml > /run/log 2>&1 &
        while read -r line; do
          echo "$(/deps/bin/quickshell ipc --any-display -p /shell/shell.qml call test $line 2>&1)"
        done"""
        self.shell = subprocess.Popen(
            [*command, "/bin/sh", "-c", script],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            text=True,
            bufsize=1,
        )
        self.wait(lambda: "Configuration Loaded" in self.text(), "load")

    def stop(self):
        if self.shell:
            self.shell.terminate()
            self.shell.communicate(timeout=10)
            self.shell = None
            (self.root / "run/log").unlink()

    def text(self):
        log = self.root / "run/log"
        return log.read_text() if log.exists() else ""

    def call(self, line):
        self.shell.stdin.write(line + "\n")
        return self.shell.stdout.readline().strip()

    def state(self):
        return json.loads(self.call("state"))

    def change(self, key, value):
        self.assertEqual(self.call(f"change {key} {json.dumps(value)}"), "")

    def calls(self):
        log = self.root / "fake/calls"
        return log.read_text().splitlines() if log.exists() else []

    def become(self, **expected):
        def ready():
            state = self.state()
            return not state["busy"] and expected.items() <= state.items()

        self.wait(ready, f"{expected}")

    def wait(self, ready, what):
        until = time.monotonic() + 12
        while time.monotonic() < until:
            if ready():
                return
            time.sleep(0.05)
        self.fail(f"Timed out: {what}\n{self.call('state')}\n{self.text()}")

    def saved(self):
        return list((self.root / "home").rglob("device.json"))

    def test_reads_and_writes_the_phone(self):
        self.install(*TOOLS)
        self.start()
        self.become(
            brightness=40,
            volume=30,
            muted=False,
            wifi=1,
            bluetooth=0,
            torch=0,
            microphone=1,
            saver=0,
            awake=0,
            battery=64,
            charging=True,
            network="Test:Net",
            error="",
        )
        for key, value, command in (
            ("wifi", 0, "nmcli radio wifi off"),
            ("bluetooth", 1, "rfkill unblock bluetooth"),
            ("torch", 1, "brightnessctl -d white:torch set 100%"),
            ("microphone", 0, "wpctl set-mute @DEFAULT_AUDIO_SOURCE@ 1"),
            ("saver", 1, "powerprofilesctl set power-saver"),
            ("muted", True, "wpctl set-mute @DEFAULT_AUDIO_SINK@ 1"),
            ("volume", 71, "wpctl set-volume @DEFAULT_AUDIO_SINK@ 71%"),
            ("brightness", 0, "brightnessctl -c backlight set 1%"),
        ):
            with self.subTest(key):
                self.change(key, value)
                self.become(**{key: 1 if key == "brightness" else value})
                self.assertIn(command, self.calls())
        self.assertFalse((self.root / "fake/unexpected").exists())

    def test_wifi_connection_follows_radio_and_live_link(self):
        self.install("nmcli")
        fake = self.root / "fake"
        (fake / "localized").touch()
        link = fake / "link"
        link.write_text("wifi:connected:Off\n")
        self.start()
        self.become(
            wifi=1, network="Off", drawerWifi="On · “Off”", settingsWifi="On · “Off”"
        )
        link.write_text("wifi:disconnected:\n")
        self.become(wifi=1, network="", drawerWifi="Disconnected")
        link.write_text("ethernet:connected:LAN\nwifi:connected:Офіс\\:Gäste\\\\入口\n")
        self.call("refresh")
        self.become(network="Офіс:Gäste\\入口", settingsWifi="On · “Офіс:Gäste\\入口”")
        self.change("wifi", 0)
        self.become(wifi=0, network="", settingsWifi="Off")
        (fake / "fail-link").touch()
        self.change("wifi", 1)
        self.become(wifi=1, network="", drawerWifi="On")
        (fake / "fail-link").unlink()
        link.write_text("wifi:connected:One\u2028Two\u2029Three\n")
        self.call("refresh")
        self.become(
            network="One\u2028Two\u2029Three", drawerWifi="On · “One Two Three”"
        )
        (fake / "wifi").write_text("\n")
        self.call("refresh")
        self.become(wifi=-1, network="", drawerWifi="Unavailable")

    def test_battery_uses_one_complete_present_system_supply(self):
        power = self.root / "power"
        for name, extra in (
            ("a-mouse", {"scope": "Device", "status": "Full"}),
            ("a-empty", {"present": "0", "status": "Unknown"}),
            ("a-incomplete", {}),
            ("a-invalid", {"capacity": "123", "status": "Charging"}),
        ):
            supply = power / name
            supply.mkdir()
            for key, value in {"type": "Battery", "capacity": "95", **extra}.items():
                (supply / key).write_text(value + "\n")
        battery = power / "battery"
        (battery / "capacity").write_text("0\n")
        self.start()
        self.become(battery=0, charging=True)
        (battery / "capacity").write_text("100\n")
        (battery / "status").write_text("Full\n")
        self.call("refresh")
        self.become(battery=100, charging=False)
        (battery / "present").write_text("0\n")
        self.call("refresh")
        self.become(battery=-1, charging=False)

    def test_a_drag_keeps_only_the_last_waiting_value(self):
        self.install(*TOOLS)
        self.start()
        self.become(brightness=40)
        for value in range(41, 91):
            self.change("brightness", value)
        self.become(brightness=90)
        self.wait(
            lambda: (self.root / "fake/brightness").read_text() == "90\n", "write"
        )
        writes = [
            c for c in self.calls() if c.startswith("brightnessctl -c backlight set")
        ]
        self.assertLess(len(writes), 45)

    def test_missing_hardware_stays_unavailable(self):
        (self.root / "power/battery/type").write_text("Mains\n")
        self.start()
        time.sleep(1)
        keys = "brightness volume wifi bluetooth torch microphone saver awake battery"
        missing = {key: -1 for key in keys.split()}
        self.become(**missing)
        for key in keys.split()[:-1]:
            self.change(key, 1)
        self.change("muted", True)
        self.become(**missing, muted=False, error="")

    def test_slow_read_is_shared_until_a_write_invalidates_it(self):
        self.install(*TOOLS)
        self.start()
        self.become(volume=30, muted=False)
        fake = self.root / "fake"
        hold = fake / "hold-sound"
        captured = fake / "captured"
        hold.touch()
        (fake / "volume").write_text("0.52\n")
        self.call("refresh")
        self.wait(captured.exists, "read volume")
        for _ in range(3):
            self.call("refresh")
        (fake / "volume").write_text("0.63\n")
        hold.unlink()
        self.become(volume=52)

        captured.unlink()
        hold.touch()
        self.call("refresh")
        self.wait(captured.exists, "read before drag")
        self.change("volume", 77)
        self.change("muted", True)
        self.wait(lambda: "MUTED" in (fake / "muted").read_text(), "mute")
        for _ in range(6):
            self.change("muted", True)
        self.assertEqual(self.state()["volume"], 77)
        self.assertFalse(self.state()["muted"])
        hold.unlink()
        self.become(volume=77, muted=True, error="")
        self.assertEqual(self.calls().count("wpctl set-mute @DEFAULT_AUDIO_SINK@ 1"), 1)

    def test_refused_switch_remains_available_for_retry(self):
        self.install(*TOOLS)
        self.start()
        self.become(wifi=1)
        refuse = self.root / "fake/refuse-wifi"
        refuse.touch()
        self.assertEqual(self.call("toggleWifi true"), "")
        self.become(
            wifi=1,
            drawerWifi="On · “Test:Net”",
            settingsWifi="On · “Test:Net”",
            error="Wi-Fi could not be changed",
        )
        refuse.unlink()
        self.assertEqual(self.call("toggleWifi false"), "")
        self.become(wifi=0, drawerWifi="Off", settingsWifi="Off", error="")
        self.assertEqual(self.calls().count("nmcli radio wifi off"), 2)

    def test_a_refused_change_shows_the_real_value(self):
        self.install(*TOOLS)
        self.start()
        self.become(brightness=40, wifi=1)
        for tool, key, value, old, title in (
            ("nmcli", "wifi", 0, -1, "Wi-Fi"),
            ("brightnessctl", "brightness", 80, -1, "Brightness"),
        ):
            with self.subTest(key):
                (self.root / f"fake/fail-{tool}").touch()
                self.change(key, value)
                self.become(**{key: old, "error": f"{title} could not be changed"})

    def test_keep_awake_lasts_as_long_as_its_lock(self):
        self.install(*TOOLS)
        self.start()
        self.become(awake=0)
        self.change("awake", 1)
        self.become(awake=1, error="")
        self.assertTrue(any("--what=idle:sleep" in c for c in self.calls()))
        self.change("awake", 0)
        self.become(awake=0, error="")
        (self.root / "fake/fail-systemd-inhibit").touch()
        self.change("awake", 1)
        self.become(awake=0, error="Keep awake could not be changed")

    def test_global_tint_survives_reload_and_rejects_invalid_preferences(self):
        self.start(simulated=True)
        self.become(tint="#87d5d3", panelColor="#304447")
        self.assertEqual(self.call("tint #B3AEF5"), "")
        self.become(tint="#b3aef5")
        self.assertNotEqual(self.state()["panelColor"], "#304447")
        self.wait(
            lambda: any(
                file.read_text() == "#b3aef5"
                for file in (self.root / "home").rglob("mobile-tint")
            ),
            "save tint",
        )
        self.stop()
        self.start(simulated=True)
        self.become(tint="#b3aef5")
        self.stop()
        (preference,) = (self.root / "home").rglob("mobile-tint")
        preference.write_text("invalid")
        self.start(simulated=True)
        self.become(tint="#87d5d3", panelColor="#304447")

    def test_failed_tint_keeps_the_palette_and_retries_the_same_color(self):
        self.start(simulated=True)
        self.assertEqual(self.call("tint #b3aef5"), "")
        self.become(tint="#b3aef5")
        (preference,) = (self.root / "home").rglob("mobile-tint")
        panel = self.state()["panelColor"]
        try:
            preference.parent.chmod(0o500)
            preference.chmod(0o400)
            self.assertEqual(self.call("editTint abc"), "")
            editor = json.loads(self.call("editor"))
            self.assertTrue(editor["saveFailed"])
            self.assertEqual(editor["text"], "#aabbcc")
            self.assertEqual(preference.read_text(), "#b3aef5")
            self.become(tint="#b3aef5", panelColor=panel)
        finally:
            preference.parent.chmod(0o700)
            preference.chmod(0o600)

        self.assertEqual(self.call("retryTint"), "")
        self.become(tint="#aabbcc")
        self.assertFalse(json.loads(self.call("editor"))["saveFailed"])
        self.assertEqual(preference.read_text(), "#aabbcc")
        self.stop()
        self.start(simulated=True)
        self.become(tint="#aabbcc")

    def test_unfinished_tint_survives_switch_and_short_rotation(self):
        self.start(simulated=True)
        self.assertEqual(self.call("editTint fa"), "")
        self.assertEqual(self.call("tint #b3aef5"), "")
        self.become(tint="#b3aef5")
        for width, height in ((350, 501), (782, 102), (630, 84)):
            self.assertEqual(self.call(f"resumeTint {width} {height}"), "")
            self.wait(
                lambda h=height: json.loads(self.call("editor"))["height"] == h,
                "resize Settings",
            )
            self.wait(lambda: json.loads(self.call("editor"))["visible"], "show tint")
            editor = json.loads(self.call("editor"))
            self.assertEqual(editor["text"], "fa")
            self.assertFalse(editor["selected"])
            self.assertTrue(editor["refused"])

    def test_only_the_clock_is_saved_on_the_phone(self):
        self.install(*TOOLS)
        self.start()
        self.become(wifi=1, hour24=True)
        self.change("hour24", False)
        self.change("torch", 1)
        self.become(torch=1)
        self.wait(self.saved, "save")
        self.assertEqual(json.loads(self.saved()[0].read_text()), {"hour24": False})
        self.stop()
        self.start()
        self.become(hour24=False)

    def test_simulator_saves_its_state_and_runs_no_tool(self):
        self.install(*TOOLS)
        self.start(simulated=True)
        wanted = {"brightness": 35, "volume": 0, "muted": True, "wifi": 0, "torch": 1}
        wanted |= {
            "bluetooth": 1,
            "microphone": 0,
            "saver": 1,
            "awake": 1,
            "hour24": False,
        }
        for key, value in wanted.items():
            self.change(key, value)
        self.call("refresh")
        self.become(**wanted)
        self.wait(
            lambda: self.saved() and "false" in self.saved()[0].read_text(), "save"
        )
        self.stop()
        self.start(simulated=True)
        self.become(**wanted)
        self.stop()
        self.saved()[0].write_text(
            '{"brightness": 0, "volume": 900, "wifi": "on", "torch": 1}'
        )
        self.start(simulated=True)
        self.become(brightness=100, volume=55, wifi=1, torch=1)
        self.stop()
        self.saved()[0].write_text("not json")
        self.start(simulated=True)
        self.become(brightness=100, volume=55, torch=0)
        self.assertEqual(self.calls(), [])

    def test_quick_settings_fit_the_small_phone(self):
        self.start(simulated=True)
        state = self.state()
        self.assertEqual(state["width"], 300)
        # 792 less the bar, sheet header, margins, spacing and Settings row.
        self.assertLessEqual(state["panel"], 550)
        self.assertGreater(state["panel"], 300)
        self.assertEqual(state["landscapeWidth"], 580)
        # Both levels and two rows of switches must fit together at 640x320.
        self.assertLessEqual(state["landscapeHeight"], 192)
        self.assertGreaterEqual(state["landscapeHeight"], 88 + 2 * 48)
        self.assertNotRegex(self.text(), r"WARN.*\.qml|ERROR|Binding loop")


if __name__ == "__main__":
    unittest.main()
