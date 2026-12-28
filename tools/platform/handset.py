"""Bind both handset packages and their SELinux labels to one private Soong module."""
import hashlib
import os
from pathlib import Path
import re
import stat
import subprocess
import sys


KEYS = Path("vendor/lineage-priv/keys/jesusos")
PUBLIC = KEYS / "jesusos_client.x509.pem"
PRIVATE = KEYS / "jesusos_client.pk8"
MODULE = KEYS / "Android.bp"
TEMPLATE = Path(__file__).with_name("handset-certificate.bp.example")


def public_key(cert):
    # Compare public keys so reissuing the public emulator key cannot satisfy this check.
    return subprocess.check_output(
        ["openssl", "x509", "-in", cert, "-pubkey", "-noout"], stderr=subprocess.DEVNULL
    )


def check_identity():
    if (KEYS.resolve() != KEYS.absolute() or not KEYS.is_dir()
            or KEYS.stat().st_uid != os.geteuid() or stat.S_IMODE(KEYS.stat().st_mode) != 0o700):
        sys.exit(f"Provide a private handset signing directory at {KEYS} (mode 700)")
    for path in (MODULE, PUBLIC, PRIVATE):
        if path.is_symlink() or not path.is_file() or path.stat().st_nlink != 1:
            sys.exit(f"Missing or linked signing input: {path}")
    # Soong alone reads the private key. Never copy it to the product or a receipt.
    if (PRIVATE.stat().st_uid != os.geteuid() or PRIVATE.stat().st_mode & 0o077
            or not PRIVATE.stat().st_size):
        sys.exit("Expected a nonempty, owner-only handset signing key")
    if MODULE.read_bytes() != TEMPLATE.read_bytes():
        sys.exit("Expected the unmodified handset certificate module")
    pem = PUBLIC.read_bytes().strip()
    if not re.fullmatch(rb"-----BEGIN CERTIFICATE-----[a-zA-Z0-9+/=\r\n]+-----END CERTIFICATE-----", pem):
        sys.exit("Expected one public X.509 certificate")
    key = public_key(PUBLIC)
    security = Path("build/make/target/product/security")
    if not (security / "testkey.x509.pem").is_file():
        sys.exit("Cannot check the AOSP test certificate")
    if any(key == public_key(cert) for cert in security.glob("*.x509.pem")):
        sys.exit("Public Android signing keys are not allowed on the handset")
    return hashlib.sha256(pem).hexdigest()


def bind(stage, digest):
    for name in ("JesusAssistant", "JesusPhoneAgent"):
        bp = stage / name / "Android.bp"
        source = bp.read_text()
        if source.count("android_app {") != 1 or "certificate:" in source:
            sys.exit(f"Unexpected app signing configuration: {name}")
        bp.write_text(source.replace("android_app {", 'android_app {\n    certificate: ":jesusos_client",'))
    # A changed certificate must invalidate the product receipt and the policy build rule.
    (stage / "runtime-policy/keys.conf").write_text(
        f"# Handset certificate sha256 {digest}\n[@JESUS_CLIENT]\nUSERDEBUG : {PUBLIC}\n"
    )


if __name__ == "__main__":
    try:
        bind(Path(sys.argv[1]), check_identity())
    except (OSError, subprocess.CalledProcessError):
        sys.exit("Could not verify the handset signing inputs or stage the certificate reference")
