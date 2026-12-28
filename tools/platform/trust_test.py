"""Check trust.py with throwaway certificates and reserved example hosts.

Usage: python3 -IB trust_test.py NEW_DIRECTORY
NEW_DIRECTORY must be outside every repository. Its contents are kept for inspection.
"""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import unittest
from xml.etree import ElementTree as ET

HERE = Path(__file__).resolve().parent
APP = HERE.parents[1] / "apps/JesusAssistant"
ANDROID = "{http://schemas.android.com/apk/res/android}"
HOST = "agent.example.test"
CA = ["-addext", "basicConstraints=critical,CA:TRUE"]
SIGN = ["-addext", "keyUsage=critical,keyCertSign,cRLSign"]
RSA = ["-newkey", "rsa:2048"]


def make(name, *args, key=RSA, days=("-days", "2")):
    out = ROOT / f"{name}.pem"
    subprocess.run(["/usr/bin/openssl", "req", "-x509", *key, "-nodes", "-subj", "/CN=Secret Subject",
                    "-keyout", ROOT / f"{name}.key", "-out", out, "-config", ROOT / "req.cnf",
                    *days, *args], check=True, capture_output=True)
    return out.read_text()


def snapshot(module):
    return {str(p.relative_to(module)): p.read_bytes() if p.is_file() else None
            for p in module.rglob("*")}


class Trust(unittest.TestCase):
    def setUp(self):
        self.dir = ROOT / self._testMethodName
        self.count = 0

    def case(self, host=HOST + "\n", ca=None):
        self.count += 1
        base = self.dir / str(self.count)
        config, module = base / "config", base / "JesusAssistant"
        config.mkdir(parents=True)
        module.mkdir()
        (config / "host").write_text(host)
        (config / "ca.pem").write_text(GOOD if ca is None else ca)
        shutil.copyfile(APP / "AndroidManifest.xml", module / "AndroidManifest.xml")
        for source in (APP / "res").rglob("*.xml"):
            target = module / "res" / source.relative_to(APP / "res")
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source, target)
        return config, module

    def run_helper(self, config, module):
        done = subprocess.run([sys.executable, "-IB", HERE / "trust.py", config, module],
                              capture_output=True, text=True)
        output = done.stdout + done.stderr
        for secret in (HOST, "Secret", "BEGIN", "Traceback", str(ROOT)):
            self.assertNotIn(secret, output)
        return done.returncode, output

    def refused(self, config, module, message):
        before = snapshot(module)
        code, output = self.run_helper(config, module)
        self.assertEqual(code, 1, output)
        self.assertIn(message, output)
        self.assertEqual(snapshot(module), before)

    def test_applies_once_to_one_host(self):
        for host in (HOST, "192.0.2.7", "agent"):
            with self.subTest(host):
                config, module = self.case(host)
                before = snapshot(module)
                self.assertEqual(self.run_helper(config, module)[0], 0)
                after = snapshot(module)
                self.assertEqual(set(after) - set(before),
                                 {"res/raw", "res/raw/jesusos_trust.pem", "res/xml/jesusos_trust.xml"})
                self.assertEqual({k for k in before if before[k] != after[k]}, {"AndroidManifest.xml"})
                self.assertEqual(after["res/raw/jesusos_trust.pem"].decode(), GOOD)

                old, new = (ET.fromstring(x["AndroidManifest.xml"]) for x in (before, after))
                attribute = new.find("application").attrib.pop(ANDROID + "networkSecurityConfig")
                self.assertEqual(attribute, "@xml/jesusos_trust")
                self.assertEqual(ET.tostring(old), ET.tostring(new))

                tree = ET.fromstring(after["res/xml/jesusos_trust.xml"])
                self.assertEqual([e.tag for e in tree], ["base-config", "domain-config"])
                self.assertEqual({e.get("cleartextTrafficPermitted") for e in tree}, {"false"})
                self.assertEqual(len(tree[0]), 0)  # other hosts keep Android's default anchors
                domains = tree.findall(".//domain")
                self.assertEqual([(d.text, d.attrib) for d in domains],
                                 [(host, {"includeSubdomains": "false"})])
                self.assertEqual([c.attrib for c in tree.findall(".//certificates")],
                                 [{"src": "@raw/jesusos_trust"}])
                for path in module.rglob("*"):
                    self.assertEqual(path.stat().st_mode & 0o777, 0o700 if path.is_dir() else 0o600)
                self.refused(config, module, "already has")

    def test_rejects_hosts(self):
        for host in ("", "\n", "*.example.test", ".example.test", "example.test.", "Example.test",
                     "https://example.test", "example.test:443", "example.test/a", "a b", "a_b.test",
                     "-a.test", "a.test\nb.test", "a.test\n\n", " a.test", "a.test\r\n",
                     "localhost", "a.localhost", "127.0.0.1", "0.0.0.0", "224.0.0.1",
                     "255.255.255.255", "192.0.2.0/24", "192.0.2", "192.0.02.1", "0x7f000001",
                     "2130706433", "::1", "[2001:db8::1]", "a<b.test", "\u0430.test",
                     "a" * 64 + ".test", "a." * 127 + "test"):
            with self.subTest(host):
                self.refused(*self.case(host), "host must" if host.isascii() else "UnicodeDecodeError")

    def test_rejects_certificates(self):
        old = ("-not_before", "20200101000000Z", "-not_after", "20200102000000Z")
        future = ("-not_before", "20900101000000Z", "-not_after", "20900102000000Z")
        body = GOOD.splitlines()
        body[-2] = ("A" if body[-2][0] != "A" else "B") + body[-2][1:]
        cases = {
            "empty": "", "junk": "Secret", "two": GOOD * 2, "comment": "# Secret\n" + GOOD,
            "key": GOOD + (ROOT / "good.key").read_text(), "only key": (ROOT / "good.key").read_text(),
            "not DER": "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n",
            "signature": "\n".join(body) + "\n",
            "leaf": make("leaf", "-addext", "basicConstraints=critical,CA:FALSE"),
            "no constraints": make("plain"),
            "cannot sign": make("nosign", *CA, "-addext", "keyUsage=critical,digitalSignature"),
            "wrong use": make("use", *CA, *SIGN, "-addext", "extendedKeyUsage=clientAuth"),
            "weak": make("weak", *CA, *SIGN, key=["-newkey", "rsa:1024"]),
            "expired": make("old", *CA, *SIGN, days=old),
            "future": make("future", *CA, *SIGN, days=future),
            "large": GOOD + "\n" * 20000,
        }
        messages = {
            "not DER": "not a valid", "signature": "badly signed", "leaf": "not a CA",
            "no constraints": "not a CA", "cannot sign": "not a CA", "wrong use": "not a CA",
            "weak": "weak", "expired": "expired", "future": "not yet valid", "large": "too large",
        }
        for name, ca in cases.items():
            with self.subTest(name):
                self.refused(*self.case(ca=ca), messages.get(name, "exactly one PEM"))

    def test_rejects_config_folder(self):
        def link(path):
            path.rename(path.with_name("real"))
            path.symlink_to(path.with_name("real"))

        for name, (message, change) in {
            "folder mode": ("mode 700", lambda c: c.chmod(0o755)),
            "file mode": ("mode 600", lambda c: (c / "ca.pem").chmod(0o644)),
            "extra": ("only host", lambda c: (c / "ca.key").touch()),
            "missing": ("only host", lambda c: (c / "host").unlink()),
            "folder link": ("without symlinks", link),
            "file link": ("OSError", lambda c: ((c / "host").rename(c.parent / "host"),
                                    (c / "host").symlink_to(c.parent / "host"))),
            "hard link": ("one link", lambda c: os.link(c / "host", c.parent / "host")),
            "fifo": ("regular file", lambda c: ((c / "host").unlink(), os.mkfifo(c / "host", 0o600))),
            "repository": ("outside every repository", lambda c: (c.parent / ".git").mkdir()),
        }.items():
            with self.subTest(name):
                config, module = self.case()
                change(config)
                self.refused(config, module, message)
        config, module = self.case()
        self.refused(os.path.relpath(config), module, "absolute")
        self.refused(config / "none", module, "FileNotFoundError")

    def test_rejects_module(self):
        def edit(old, new):
            def change(module):
                path = module / "AndroidManifest.xml"
                text = path.read_text()
                self.assertIn(old, text)
                path.write_text(text.replace(old, new, 1))
            return change

        cleartext = 'android:usesCleartextTraffic="false"'
        for name, (message, change) in {
            "existing": ("already has a network", edit(cleartext, cleartext + ' android:networkSecurityConfig="@xml/other"')),
            "cleartext": ("forbid cleartext", edit(cleartext, 'android:usesCleartextTraffic="true"')),
            "no cleartext rule": ("forbid cleartext", edit(cleartext, "")),
            "package": ("JesusAssistant manifest", edit("org.jesusos.assistant", "org.example")),
            "comment": ("one application tag", edit("<queries>", "<!-- <application > --><queries>")),
            "two": ("JesusAssistant manifest", edit("</manifest>", "<application /></manifest>")),
            "malformed": ("ParseError", edit("</manifest>", "")),
            "resource": ("already has trust", lambda m: (m / "res/xml/jesusos_trust.xml").touch()),
            "variant": ("already has trust", lambda m: ((m / "res/xml-v34").mkdir(),
                                  (m / "res/xml-v34/jesusos_trust.xml").touch())),
            "resource link": ("real directories", lambda m: (m / "res/raw").symlink_to(m / "res/xml")),
            "hard link": ("one link", lambda m: os.link(m / "AndroidManifest.xml", m.parent / "source.xml")),
            "manifest link": ("OSError", lambda m: ((m / "AndroidManifest.xml").rename(m.parent / "source.xml"),
                                        (m / "AndroidManifest.xml").symlink_to(m.parent / "source.xml"))),
            "mode": ("mode 700", lambda m: m.chmod(0o755)),
            "repository": ("outside every repository", lambda m: (m / ".git").touch()),
            "source export": ("not a source tree", lambda m: (m.parent.parent / "tools/platform").mkdir(parents=True)),
        }.items():
            with self.subTest(name):
                config, module = self.case()
                change(module)
                self.refused(config, module, message)

    def test_rejects_tracked_source(self):
        config, _ = self.case()
        self.refused(config, APP, "STAGED_MODULE")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: python3 -IB trust_test.py NEW_DIRECTORY")
    os.umask(0o077)
    ROOT = Path(sys.argv[1]).absolute()
    ROOT.mkdir()
    (ROOT / "req.cnf").write_text("[req]\ndistinguished_name=dn\n[dn]\n")
    GOOD = make("good", *CA, *SIGN)
    unittest.main(argv=sys.argv[:1])
