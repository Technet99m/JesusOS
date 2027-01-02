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
TEMPLATE = Path(__file__).with_name("handset-certificate.bp.example")


def public_key(cert):
    # Compare public keys so reissuing the public emulator key cannot satisfy this check.
    return subprocess.check_output(
        ["openssl", "x509", "-in", cert, "-pubkey", "-noout"], stderr=subprocess.DEVNULL
    )


def check_identity(keys=KEYS, name="jesusos_client"):
    module = keys / "Android.bp"
    public = keys / f"{name}.x509.pem"
    private = keys / f"{name}.pk8"
    if (keys.resolve() != keys.absolute() or not keys.is_dir()
            or keys.stat().st_uid != os.geteuid() or stat.S_IMODE(keys.stat().st_mode) != 0o700):
        sys.exit(f"Provide a private handset signing directory at {keys} (mode 700)")
    for path in (module, public, private):
        if path.is_symlink() or not path.is_file() or path.stat().st_nlink != 1:
            sys.exit(f"Missing or linked signing input: {path}")
    # Soong alone reads the private key. Never copy it to the product or a receipt.
    if (private.stat().st_uid != os.geteuid() or private.stat().st_mode & 0o077
            or not private.stat().st_size):
        sys.exit("Expected a nonempty, owner-only handset signing key")
    if module.read_bytes() != TEMPLATE.read_bytes().replace(b"jesusos_client", name.encode()):
        sys.exit("Expected the unmodified handset certificate module")
    pem = public.read_bytes().strip()
    if not re.fullmatch(rb"-----BEGIN CERTIFICATE-----[a-zA-Z0-9+/=\r\n]+-----END CERTIFICATE-----", pem):
        sys.exit("Expected one public X.509 certificate")
    key = public_key(public)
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
        stage = Path(sys.argv[1])
        bind(stage, check_identity())
        if (stage / "JesusRelay").is_dir():
            keys = KEYS.parent / "relay"
            digest = check_identity(keys, "jesusos_relay")
            signer = public_key(keys / "jesusos_relay.x509.pem")
            others = [PUBLIC, *KEYS.parent.glob("*.x509.pem"), *KEYS.parent.glob("wireguard/*.x509.pem")]
            if any(signer == public_key(cert) for cert in others):
                sys.exit("Telex requires a separate signing identity")
            with (stage / "JesusRelay/Android.bp").open("a") as bp:
                bp.write(f"// Telex certificate sha256 {digest}\n")
        if (stage / "JesusWireGuard").is_dir():
            keys = KEYS.parent / "wireguard"
            digest = check_identity(keys, "jesusos_wg")
            signer = public_key(keys / "jesusos_wg.x509.pem")
            others = [PUBLIC, *KEYS.parent.glob("*.x509.pem"), *KEYS.parent.glob("relay/*.x509.pem")]
            if any(signer == public_key(cert) for cert in others):
                sys.exit("WireGuard requires a separate signing identity")
            with (stage / "JesusWireGuard/Android.bp").open("a") as bp:
                bp.write(f"// WireGuard certificate sha256 {digest}\n")
    except (OSError, subprocess.CalledProcessError):
        sys.exit("Could not verify the handset signing inputs or stage the certificate reference")
