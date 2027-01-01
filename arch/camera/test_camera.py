"""Run the shipped camera in a sandbox with no device, session bus or network."""

import json
import os
import shutil
import struct
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
PACKAGE = HERE.parent / "package"
CACHE = Path(os.getenv("XDG_CACHE_HOME", Path.home() / ".cache"))
DEPS = CACHE / "jesusos-simulator/current"
# Every program the camera may start.
TOOLS = ["sh", "timeout", "mkdir", "find", "sync", "tail", "od", "mv", "rm"]


@unittest.skipUnless(
    (DEPS / "bin/quickshell").exists() and shutil.which("bwrap"),
    "needs arch/simulator/prepare and bwrap",
)
class Camera(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(prefix="jos-camera.")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for name in ("bin", "home", "run", "shell"):
            (self.root / name).mkdir()
        for name in TOOLS:
            (self.root / "bin" / name).symlink_to(f"/usr/bin/{name}")
        for file in PACKAGE.glob("Camera*.qml"):
            shutil.copy(file, self.root / "shell")
        for name in ("MobileTheme.qml", "Tint.js"):
            shutil.copy(PACKAGE / name, self.root / "shell")
        shutil.copy(HERE / "shell.qml", self.root / "shell")
        self.pictures = self.root / "home/Pictures"
        self.shell = None
        self.addCleanup(self.stop)

    def start(self, simulated=True):
        root = self.root
        command = ["bwrap", "--unshare-all", "--die-with-parent", "--new-session"]
        command += ["--clearenv", "--dev", "/dev", "--proc", "/proc", "--tmpfs", "/tmp"]
        for source, target in (
            ("/usr", "/usr"),
            ("/etc/fonts", "/etc/fonts"),
            (DEPS, "/deps"),
            (root / "shell", "/shell"),
            (root / "bin", "/bin"),
        ):
            command += ["--ro-bind", source, target]
        for target in ("/lib", "/lib64"):
            command += ["--symlink", "usr/lib", target]
        for name in ("home", "run"):
            command += ["--bind", root / name, f"/{name}"]
        env = {
            "PATH": "/bin",
            "HOME": "/home",
            "XDG_RUNTIME_DIR": "/run",
            "LANG": "C.UTF-8",
            "LD_LIBRARY_PATH": "/deps/lib",
            "QT_QUICK_BACKEND": "software",
            "QT_QPA_PLATFORM": "offscreen",
        }
        if simulated:
            env["JESUSOS_SIMULATOR"] = "1"
        for item in env.items():
            command += ["--setenv", *item]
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

    def do(self, action):
        self.assertEqual(self.call(f"call {action}"), "")

    def state(self):
        return json.loads(self.call("state"))

    def become(self, **expected):
        self.wait(lambda: expected.items() <= self.state().items(), f"{expected}")

    def wait(self, ready, what):
        until = time.monotonic() + 12
        while time.monotonic() < until:
            if ready():
                return
            time.sleep(0.05)
        self.fail(f"Timed out: {what}\n{self.text()}")

    def files(self):
        return sorted(f.name for f in self.pictures.iterdir())

    def clean(self):
        self.assertNotRegex(self.text(), r"WARN.*\.qml|ERROR|Binding loop")

    def test_keeps_a_real_image_and_discards_a_retake(self):
        self.start()
        self.become(available=True, mode="live", pictures="/home/Pictures")
        self.do("shutter")
        self.become(mode="review")
        self.do("retake")
        self.become(mode="live")
        self.assertFalse(self.pictures.exists())
        for count in (1, 2):
            self.do("shutter")
            self.become(mode="review")
            self.do("keep")
            self.become(mode="live", error="")
            self.assertEqual(len(self.files()), count)
        names = self.files()
        for name in names:
            self.assertRegex(name, r"^IMG_\d{8}_\d{6}_\d{3}\.png$")
            image = (self.pictures / name).read_bytes()
            self.assertEqual(image[:8], b"\x89PNG\r\n\x1a\n")
            self.assertEqual(struct.unpack(">II", image[16:24]), (1080, 1440))
            self.assertIn(b"IEND", image[-12:])
            self.assertGreater(len(image), 20000)
        # Newest first, also after a restart.
        newest = [f"/home/Pictures/{name}" for name in reversed(names)]
        self.become(photos=newest)
        self.clean()
        self.stop()
        self.start()
        self.become(photos=newest)

    def test_rotation_keeps_the_preview_and_a_single_capture(self):
        self.start()
        for width, preview in ((630, [195, 260]), (558, [195, 260]), (470, [150, 200])):
            self.call(f"resize {width} 260")
            self.become(mode="live", preview=preview)
        self.do("shutter")
        self.become(mode="review", preview=[150, 200])
        self.call("resize 450 980")
        self.become(mode="review", preview=[450, 600])
        self.do("keep")
        self.do("keep")
        self.become(mode="live", error="")
        self.assertEqual(len(self.files()), 1)
        self.clean()

    def test_a_failed_save_keeps_the_photo_for_a_retry(self):
        self.pictures.mkdir(mode=0o500)
        self.start()
        self.do("shutter")
        self.become(mode="review")
        self.do("keep")
        self.become(mode="review", error="Couldn't save. Check storage.", photos=[])
        self.pictures.chmod(0o700)
        self.assertEqual(self.files(), [])
        # Nothing may remain when the photo was written but not made durable.
        sync = self.root / "bin/sync"
        sync.unlink()
        sync.symlink_to("/usr/bin/false")
        self.do("keep")
        self.become(mode="saving")
        self.become(mode="review", photos=[])
        self.assertEqual(self.files(), [])
        sync.unlink()
        sync.symlink_to("/usr/bin/sync")
        self.do("keep")
        self.become(mode="live", error="")
        self.assertEqual(len(self.files()), 1)

    def test_nonempty_failed_and_partial_writes_never_reach_photos(self):
        self.start()
        self.call("resize 470 260")
        self.do("shutter")
        self.become(mode="review")
        self.call("refuseOnce")
        self.do("keep")
        self.become(mode="review", error="Couldn't save. Check storage.", photos=[])
        self.assertEqual(self.files(), [])

        # Lose just the last byte of the hidden PNG despite a successful sync.
        sync = self.root / "bin/sync"
        sync.unlink()
        sync.write_text('#!/bin/sh\nexec /usr/bin/truncate -s -1 "$1"\n')
        sync.chmod(0o755)
        self.do("keep")
        self.become(mode="review", error="Couldn't save. Check storage.", photos=[])
        self.assertEqual(self.files(), [])
        sync.unlink()
        sync.symlink_to("/usr/bin/sync")
        self.call("resize 350 732")
        self.do("keep")
        self.do("keep")
        self.become(mode="live", error="", decoded=[1080, 1440])
        (name,) = self.files()
        self.become(photos=[f"/home/Pictures/{name}"])
        self.clean()

    def test_closing_finishes_a_save(self):
        sync = self.root / "bin/sync"
        sync.unlink()
        sync.write_text('#!/bin/sh\n/usr/bin/sleep 1\nexec /usr/bin/sync "$@"\n')
        sync.chmod(0o755)
        self.start()
        self.do("shutter")
        self.become(mode="review")
        self.do("keep")
        self.do("closed")
        self.become(mode="saving")
        self.become(destroyed=True)
        self.assertRegex(" ".join(self.files()), r"^IMG_\S+\.png$")

    def test_timer_counts_down_and_cancels(self):
        self.start()
        self.call("set delay 3")
        self.do("shutter")
        self.become(mode="counting", left=2)
        self.do("shutter")
        self.become(mode="live")
        time.sleep(2.5)
        self.become(mode="live")
        began = time.monotonic()
        self.do("shutter")
        self.become(mode="review")
        self.assertGreater(time.monotonic() - began, 2.9)

    def test_the_phone_has_no_camera_but_shows_its_photos(self):
        self.pictures.mkdir()
        (self.pictures / "IMG_20260101_000000_000.png").write_bytes(b"damaged")
        (self.pictures / "other.png").write_bytes(b"")
        self.start(simulated=False)
        self.become(
            available=False,
            mode="live",
            photos=["/home/Pictures/IMG_20260101_000000_000.png"],
        )
        self.do("shutter")
        time.sleep(0.5)
        self.become(mode="live", error="")
        self.assertEqual(len(self.files()), 2)


if __name__ == "__main__":
    unittest.main()
