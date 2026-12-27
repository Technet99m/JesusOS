"""Check the staged web client and tool executables against the pinned releases.

Usage: JESUSOS_LOCAL=... python3 -IB product_test.py NEW_DIRECTORY
Needs the artifacts.sh and rootfs.sh outputs. Runs none of the staged programs.
Keeps about 4 GB in NEW_DIRECTORY for inspection and deletes nothing.
"""
from pathlib import Path
import hashlib
import json
import os
import re
import subprocess
import sys
import tarfile
import unittest

HERE = Path(__file__).resolve().parent
LOCAL = Path(os.environ.get("JESUSOS_LOCAL", "/root/dev/JesusOS-local"))
ARCHIVE = LOCAL / "artifact-work/dl/t3-0.1.18-linux-x64.tar.gz"
ARCHIVE_SHA = "f0e117ca1fd9319a6161db432f99db7f51ef26d59e1efdb5dd3001eab97f75b2"
HELPERS = ("jesusd", "t3bridge", "phone-mcp")


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def stage(name, root):
    return subprocess.run([sys.executable, "-IB", HERE / "product.py", root, WORK / name, WORK / "helpers"],
                          capture_output=True, text=True)


def modules(out):
    """The generated Android.bp as {install directory: {file name: staged source}}."""
    found = {}
    for block in (out / "Android.bp").read_text().split("prebuilt_bin {\n")[1:]:
        (directory,) = re.findall(r'relative_install_path: "(.*)"', block)
        lists = {prop: re.findall(r'^        "(.*)",$', body, re.M)
                 for prop, body in re.findall(r"^    (srcs|dsts): \[\n(.*?)^    \],$", block, re.M | re.S)}
        if len(lists["srcs"]) != len(set(lists["dsts"])) or directory in found:
            raise ValueError(directory)
        found[directory] = dict(zip(lists["dsts"], lists["srcs"]))
    return found


class Client(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        result = stage("good", LOCAL)
        if result.returncode:
            raise AssertionError(result.stderr)
        cls.out = WORK / "good"
        cls.files = {os.path.normpath(f"{d}/{name}"): cls.out / src
                     for d, group in modules(cls.out).items() for name, src in group.items()}
        cls.client = {name.removeprefix("jos/client/"): path for name, path in cls.files.items()
                      if name.startswith("jos/client/")}

    def test_matches_release(self):
        self.assertEqual(digest(ARCHIVE), ARCHIVE_SHA)
        prefix, want = "t3-linux-x64/client/", {}
        with tarfile.open(ARCHIVE) as tar:
            for member in tar:
                if member.name.startswith(prefix) and not member.isdir():
                    self.assertTrue(member.isreg(), member.name)
                    want[member.name.removeprefix(prefix)] = hashlib.file_digest(
                        tar.extractfile(member), "sha256").hexdigest()
        self.assertEqual({name: digest(path) for name, path in self.client.items()}, want)

    def test_tool_dispatch_files(self):
        # The CLI locates its code host beside itself and its sandbox helper in a subdirectory.
        archive = LOCAL / "artifact-work/dl/codex-package-x86_64-unknown-linux-musl.tar.gz"
        self.assertEqual(digest(archive), "2cb8bcc392ab7d5a18e767bbd7350fbd88d499ada25d6ba7baaf33dc10b70cb2")
        targets = {"bin/codex": "codex", "bin/codex-code-mode-host": "codex-code-mode-host",
                   "codex-path/rg": "rg", "codex-resources/bwrap": "codex-resources/bwrap"}
        with tarfile.open(archive, "r|gz") as tar:
            for member in tar:
                if member.name not in targets:
                    continue
                self.assertTrue(member.isreg())
                installed = self.files["jos/" + targets.pop(member.name)]
                with tar.extractfile(member) as source:
                    self.assertEqual(digest(installed), hashlib.file_digest(source, "sha256").hexdigest())
        self.assertFalse(targets)

    def test_layout(self):
        # T3 resolves client/index.html next to its own executable.
        self.assertIn("jos/t3", self.files)
        page = self.client["index.html"].read_text()
        links = set(re.findall(r'(?:src|href)="/([^"]+)"', page))
        self.assertTrue(any(link.endswith(".js") for link in links))
        built = json.loads(self.client[".vite/manifest.json"].read_text())
        for entry in built.values():
            links |= {entry["file"], *entry.get("css", []), *entry.get("assets", [])}
        self.assertLessEqual(links, self.client.keys())
        for name in self.client:
            self.assertRegex(name, r"^[A-Za-z0-9_./-]+$")

    def test_permissions(self):
        for path in self.out.iterdir():
            self.assertEqual(path.lstat().st_mode, 0o100600, path)

    def test_notices(self):
        self.assertEqual(digest(self.files["jos/T3-LICENSE"]), digest(HERE / "T3-LICENSE"))
        notices = json.loads(self.client["third-party-licenses.json"].read_text())["entries"]
        self.assertTrue(any("web" in entry["bundles"] for entry in notices))
        self.assertTrue(all(entry["license"] and entry["noticeText"] for entry in notices))
        self.assertTrue([n for n in self.client if n.startswith("assets/LICENSE_LIBERATION-")])

    def test_rejects_changes(self):
        def missing(client):
            (client / "third-party-licenses.json").unlink()

        def changed(client):
            # Replace the hard link so that the original stays intact.
            page = (client / "index.html").read_bytes()
            (client / "index.html").unlink()
            (client / "index.html").write_bytes(page + b"\n")

        def extra(client):
            (client / "assets/extra.js").write_text("")

        def link(client):
            (client / "extra.html").symlink_to("index.html")

        for change, error in ((missing, "Unexpected product"), (changed, "Unexpected product"),
                              (extra, "Unexpected product"), (link, "client/extra.html")):
            with self.subTest(change.__name__):
                root = WORK / f"root-{change.__name__}"
                root.mkdir()
                subprocess.run(["cp", "-al", LOCAL / "bin", root / "bin"], check=True)
                (root / "base").symlink_to(LOCAL / "base")
                change(root / "bin/client")
                result = stage(change.__name__, root)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(error, result.stderr)
                self.assertFalse((WORK / change.__name__ / "Android.bp").exists())


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    WORK = Path(sys.argv.pop()).absolute()
    WORK.mkdir(mode=0o700)
    (WORK / "helpers").mkdir()
    for helper in HELPERS:
        (WORK / "helpers" / helper).write_bytes(b"stub")
    unittest.main()
