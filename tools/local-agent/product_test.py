"""Check the staged web client and tool executables against the pinned releases.

Usage: JESUSOS_LOCAL=... python3 -IB product_test.py NEW_DIRECTORY
JESUSOS_ARCH=arm64 checks the arm64 tree instead, which JESUSOS_LOCAL must then name.
Needs the artifacts.sh and rootfs.sh (x86_64) or arm64-glibc.sh outputs. Runs none of the staged programs.
Keeps the good output, about 700 MB, in NEW_DIRECTORY for inspection. Outputs that
product.py rejected are removed once checked, so the peak is about 1.4 GB.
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
# T3 and Codex archive names and hashes, ELF machine, readelf's name for it, loader
T3_ARCH, ARCHIVE_SHA, CODEX_ARCH, CODEX_SHA, MACHINE, MACHINE_NAME, LOADER = {
    "x86_64": ("x64", "f0e117ca1fd9319a6161db432f99db7f51ef26d59e1efdb5dd3001eab97f75b2",
               "x86_64", "2cb8bcc392ab7d5a18e767bbd7350fbd88d499ada25d6ba7baaf33dc10b70cb2",
               62, "Advanced Micro Devices X86-64", "ld-linux-x86-64.so.2"),
    "arm64": ("arm64", "2ca70437fa3e5ab01db0c9f97a8d4a8e9cd5f774815522816536f1ba6ed09bb5",
              "aarch64", "bb96fb69894e0047233cb116a231cb14048c48245dd3a78cc4133925e5c580d8",
              183, "AArch64", "ld-linux-aarch64.so.1"),
}[ARCH := os.environ.get("JESUSOS_ARCH", "x86_64")]
LOCAL = Path(os.environ["JESUSOS_LOCAL"] if ARCH != "x86_64" else
             os.environ.get("JESUSOS_LOCAL", "/root/dev/JesusOS-local"))
ARCHIVE = LOCAL / f"artifact-work/dl/t3-0.1.18-linux-{T3_ARCH}.tar.gz"
HELPERS = ("jesusd", "t3bridge", "phone-mcp")


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def stage(name, root, helpers="helpers", arch=ARCH):
    return subprocess.run([sys.executable, "-IB", HERE / "product.py", root, WORK / name, WORK / helpers],
                          capture_output=True, text=True, env=os.environ | {"JESUSOS_ARCH": arch})


def reject(case, name, error, *args, **options):
    """Expect product.py to fail with error, then free what it had already copied."""
    result = stage(name, *args, **options)
    case.assertNotEqual(result.returncode, 0)
    case.assertIn(error, result.stderr)
    case.assertFalse((WORK / name / "Android.bp").exists())
    for path in (WORK / name).glob("asset*"):
        path.unlink()


def write_helpers(name, machine):
    """ELF headers only: enough for product.py, which never runs a helper."""
    (WORK / name).mkdir()
    for helper in HELPERS:
        (WORK / name / helper).write_bytes(b"\x7fELF\x02\x01" + bytes(12) + machine.to_bytes(2, "little") + bytes(44))


def readelf(option, path):
    return subprocess.run(["readelf", option, path], check=True, capture_output=True, text=True,
                          env=os.environ | {"LC_ALL": "C"}).stdout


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
        prefix, want = f"t3-linux-{T3_ARCH}/client/", {}
        with tarfile.open(ARCHIVE) as tar:
            for member in tar:
                if member.name.startswith(prefix) and not member.isdir():
                    self.assertTrue(member.isreg(), member.name)
                    want[member.name.removeprefix(prefix)] = hashlib.file_digest(
                        tar.extractfile(member), "sha256").hexdigest()
        actual = {name: digest(path) for name, path in self.client.items()}
        view = "assets/ChatView-C7QGXF8Z.js"
        self.assertEqual(actual.pop(view), "cde193cea49712eac2cee357d7c8b8b1b25e3cd39cbce464ce8b8f5e76829640")
        restored, count = re.subn(rb'(?<=B=p!==null&&P.has\(tu\(p\)\))&&![^,]+(?=,ee=)', b"",
                                  self.client[view].read_bytes())
        self.assertEqual(count, 1)
        self.assertEqual(hashlib.sha256(restored).hexdigest(), want.pop(view))
        self.assertEqual(actual, want)

    def test_tool_dispatch_files(self):
        # The CLI locates its code host beside itself and its sandbox helper in a subdirectory.
        archive = LOCAL / f"artifact-work/dl/codex-package-{CODEX_ARCH}-unknown-linux-musl.tar.gz"
        self.assertEqual(digest(archive), CODEX_SHA)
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

    def test_native_files(self):
        """Every ELF file is for this architecture and finds its libraries and symbol versions."""
        elves = {}
        for name, path in self.files.items():
            with path.open("rb") as f:
                if f.read(4) == b"\x7fELF" and name.removeprefix("jos/") not in HELPERS:
                    elves[name.removeprefix("jos/")] = path
        self.assertLessEqual({"t3", "codex", "rg", "ld.so", "libc.so.6"}, elves.keys())
        self.assertTrue([n for n in elves if n.startswith("node_modules/")])
        provided = {name.replace("ld.so", LOADER): set(re.findall(r"Name: (\S+)", readelf("-VW", path)
                                                                  .split("Version needs")[0]))
                    for name, path in elves.items() if "/" not in name and (name == "ld.so" or ".so." in name)}
        for name, path in elves.items():
            with self.subTest(name):
                self.assertRegex(readelf("-hW", path), rf"Machine: +{MACHINE_NAME}\n")
                if "/musl_" in name:
                    continue  # koffi ships this one for musl systems and never loads it here.
                for library in re.findall(r"\(NEEDED\).*\[(.+)\]", readelf("-dW", path)):
                    self.assertIn(library, provided)
                needs = readelf("-VW", path).partition("Version needs")[2]
                for library, versions in re.findall(r"File: (\S+)(.*?)(?=File: |\Z)", needs, re.S):
                    self.assertLessEqual(set(re.findall(r"Name: (\S+)", versions)), provided[library])
        self.assertIn("interpreter: /product/bin/jos/ld.so]", readelf("-lW", elves["t3"]))

    def test_rejects_other_architecture(self):
        reject(self, "unknown", "KeyError: 'riscv64'", LOCAL, arch="riscv64")
        self.assertFalse((WORK / "unknown").exists())
        reject(self, "other", "ValueError: t3", LOCAL, arch={"x86_64": "arm64", "arm64": "x86_64"}[ARCH])

    @unittest.skipIf(ARCH == "x86_64", "only checked for arm64")
    def test_rejects_wrong_helpers(self):
        write_helpers("wrong-helpers", 62)
        reject(self, "wrong", f"jesusd: expected {ARCH} ELF", LOCAL, helpers="wrong-helpers")

    def test_layout(self):
        bp = (self.out / "Android.bp").read_text()
        self.assertIn('name: "jesus-peer-guard"', bp)
        self.assertIn('required: ["jesus-peer-guard"', bp)
        self.assertEqual(digest(self.out / "peer_guard.c"), digest(HERE / "peer_guard.c"))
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
                reject(self, change.__name__, error, root)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    WORK = Path(sys.argv.pop()).absolute()
    WORK.mkdir(mode=0o700)
    write_helpers("helpers", MACHINE)
    unittest.main()
