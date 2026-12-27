"""Trust one private CA for one exact HTTPS host in a staged copy of JesusAssistant.

Usage: python3 -IB trust.py CONFIG_DIR STAGED_MODULE
See trust.md. Messages never include the host, the certificate or a path.
"""
from pathlib import Path
import ipaddress
import os
import re
import ssl
import stat
import subprocess
import sys
from xml.etree import ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
NAME = "jesusos_trust"
LABEL = r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
PEM = re.compile(r"-----BEGIN CERTIFICATE-----\n[A-Za-z0-9+/=\n]+\n-----END CERTIFICATE-----\n?")
CONFIG = """<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <domain-config cleartextTrafficPermitted="false">
        <domain includeSubdomains="false">{host}</domain>
        <trust-anchors>
            <certificates src="@raw/{name}" />
        </trust-anchors>
    </domain-config>
</network-security-config>
"""


class Refused(Exception):
    pass


def need(ok, message):
    if not ok:
        raise Refused(message)


def private_dir(arg, what):
    path = Path(arg)
    info = path.lstat()
    need(path.is_absolute() and os.path.realpath(path) == str(path),
         f"{what} must be an absolute path without symlinks")
    need(stat.S_ISDIR(info.st_mode) and stat.S_IMODE(info.st_mode) == 0o700
         and info.st_uid == os.geteuid(), f"{what} must be your own directory with mode 700")
    need(not any(os.path.lexists(p / mark) for p in (path, *path.parents)
                 for mark in (".git", ".repo")), f"{what} must be outside every repository")
    return path


def read(path, what, limit, private=False):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC)
    with open(fd, "rb") as f:
        info = os.fstat(fd)
        need(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and info.st_uid == os.geteuid(),
             f"{what} must be your own regular file with one link")
        need(not private or stat.S_IMODE(info.st_mode) == 0o600, f"{what} must have mode 600")
        data = f.read(limit + 1)
    need(len(data) <= limit, f"{what} is too large")
    return data


def write(path, data):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with open(fd, "wb") as f:
        f.write(data)


def parse_host(data):
    host = data.decode("ascii").removesuffix("\n")
    try:
        ip = ipaddress.IPv4Address(host)
    except ValueError:
        # A name must not end in a numeric label, which a browser could read as an IPv4 address.
        need(len(host) <= 253 and re.fullmatch(rf"(?:{LABEL}\.)*{LABEL}", host)
             and host.rsplit(".", 1)[-1][0].isalpha(),
             "host must be one exact lowercase domain or IPv4 address, without a scheme or port")
        need(host.rsplit(".", 1)[-1] != "localhost", "host must not be loopback")
    else:
        need(not (ip.is_loopback or ip.is_unspecified or ip.is_multicast or ip.is_reserved
                  or ip in ipaddress.IPv4Network("0.0.0.0/8")),
             "host must be a unicast address other than loopback")
    return host


def openssl(*args, data, **options):
    # Output can name the certificate, so it is only ever inspected here.
    return subprocess.run(["/usr/bin/openssl", *args], input=data, capture_output=True,
                          env={"LC_ALL": "C", "OPENSSL_CONF": "/dev/null"}, timeout=20, **options)


def parse_ca(data):
    text = data.decode("ascii")
    need(PEM.fullmatch(text), "ca.pem must hold exactly one PEM certificate and nothing else")
    der = ssl.PEM_cert_to_DER_cert(text)
    pem = ssl.DER_cert_to_PEM_cert(der).encode()
    parsed = openssl("x509", "-outform", "DER", data=pem)
    need(parsed.returncode == 0 and parsed.stdout == der, "ca.pem is not a valid certificate")
    purpose = openssl("x509", "-noout", "-purpose", data=pem)
    need(purpose.returncode == 0 and b"SSL server CA : Yes" in purpose.stdout.splitlines(),
         "ca.pem is not a CA for TLS servers")
    # Dates, key strength and, for a self-signed certificate, its signature.
    with open(os.memfd_create("ca"), "wb", buffering=0) as anchor:
        anchor.write(pem)
        checked = openssl("verify", "-no-CAfile", "-no-CApath", "-no-CAstore", "-partial_chain",
                          "-check_ss_sig", "-auth_level", "2",
                          "-trusted", f"/proc/self/fd/{anchor.fileno()}",
                          data=pem, pass_fds=[anchor.fileno()])
    need(checked.returncode == 0, "ca.pem is expired, not yet valid, weak or badly signed")
    return pem


def edit_manifest(data):
    text = data.decode("utf-8")
    root = ET.fromstring(text)
    apps = root.findall("application")
    need(root.tag == "manifest" and root.get("package") == "org.jesusos.assistant"
         and len(apps) == 1, "expected the JesusAssistant manifest")
    need(apps[0].get(ANDROID + "networkSecurityConfig") is None,
         "the manifest already has a network security config")
    need(apps[0].get(ANDROID + "usesCleartextTraffic") == "false",
         "expected the manifest to forbid cleartext traffic")
    edited, count = re.subn(r"<application(?=\s)",
                            f'<application\n        android:networkSecurityConfig="@xml/{NAME}"', text)
    need(count == 1, "expected one application tag in the manifest")
    result = ET.fromstring(edited)
    value = result.find("application").attrib.pop(ANDROID + "networkSecurityConfig", None)
    need(value == f"@xml/{NAME}" and ET.tostring(result) == ET.tostring(root),
         "could not edit the manifest safely")
    return edited.encode()


def apply(config_dir, staged_module):
    config = private_dir(config_dir, "CONFIG_DIR")
    module = private_dir(staged_module, "STAGED_MODULE")
    need(config != module and config not in module.parents and module not in config.parents,
         "CONFIG_DIR and STAGED_MODULE must be separate")
    # A source export has no .git, but it does have the rest of the tree.
    need(not os.path.lexists(module.parent.parent / "tools/platform"),
         "STAGED_MODULE must be a staged copy, not a source tree")
    need({p.name for p in config.iterdir()} == {"host", "ca.pem"},
         "CONFIG_DIR must hold only host and ca.pem")
    host = parse_host(read(config / "host", "host", 1024, private=True))
    pem = parse_ca(read(config / "ca.pem", "ca.pem", 16384, private=True))

    manifest = module / "AndroidManifest.xml"
    edited = edit_manifest(read(manifest, "the manifest", 1 << 20))
    res = module / "res"
    folders = [res / "raw", res / "xml"]
    for folder in (res, *folders):
        need(not os.path.lexists(folder) or stat.S_ISDIR(folder.lstat().st_mode),
             "resource folders must be real directories")
    # Any qualified variant, such as xml-v34, would replace the file written here.
    need(not any(res.glob(f"*/{NAME}*")), "the staged copy already has trust resources")

    for folder in (res, *folders):
        folder.mkdir(mode=0o700, exist_ok=True)
    write(res / "raw" / f"{NAME}.pem", pem)
    write(res / "xml" / f"{NAME}.xml", CONFIG.format(host=host, name=NAME).encode())
    # Last, so that an interrupted run leaves the default trust in place.
    pending = module / f".{NAME}"
    write(pending, edited)
    os.replace(pending, manifest)


def main(args):
    if len(args) != 2:
        return "Usage: python3 -IB trust.py CONFIG_DIR STAGED_MODULE"
    try:
        apply(*args)
    except Refused as error:
        return f"Private trust refused: {error}"
    except (OSError, ValueError, SyntaxError, subprocess.SubprocessError) as error:
        # The text of these can include private paths or values.
        return f"Private trust refused: invalid or unreadable input ({type(error).__name__})"
    print("Added private trust for one HTTPS host to the staged copy")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
