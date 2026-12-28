"""Stage a pinned release APK in the fresh private product tree for Soong to sign."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
from zipfile import BadZipFile, ZipFile


TARGETS = {
    "amd64": ("x86_64", 62, "testkey"),
    "arm64": ("arm64-v8a", 183, ":jesusos_client"),
}


def copy_apk(destination):
    raw = os.environ.get("JESUSOS_MOBILE_APK", "")
    digest = os.environ.get("JESUSOS_MOBILE_SHA256", "")
    if not re.fullmatch("[0-9a-f]{64}", digest):
        sys.exit("Set JESUSOS_MOBILE_SHA256 to the lowercase release APK digest")
    source = Path(raw)
    if not source.is_absolute() or str(source.resolve(strict=True)) != raw:
        sys.exit("JESUSOS_MOBILE_APK must be an absolute path without symlinks")
    before = source.lstat()
    if not stat.S_ISREG(before.st_mode) or before.st_nlink != 1:
        sys.exit("Expected a regular, unlinked mobile APK")
    with os.fdopen(os.open(source, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as src:
        if not os.path.samestat(before, os.fstat(src.fileno())):
            sys.exit("Mobile APK changed before staging")
        with destination.open("xb") as out:
            shutil.copyfileobj(src, out)
    after = source.lstat()
    if (not os.path.samestat(before, after) or before.st_ctime_ns != after.st_ctime_ns
            or str(source.resolve(strict=True)) != raw):
        sys.exit("Mobile APK changed during staging")
    # Inspect the same bytes that Soong will consume.
    actual = hashlib.sha256()
    with destination.open("rb") as staged:
        for block in iter(lambda: staged.read(1024 * 1024), b""):
            actual.update(block)
    if actual.hexdigest() != digest:
        sys.exit("Mobile APK SHA-256 mismatch")


def check_apk(apk, abi, machine):
    with ZipFile(apk) as archive:
        names = archive.namelist()
        native = f"lib/{abi}/libappmodules.so"
        if len(set(names)) != len(names):
            sys.exit("Duplicate mobile APK entries")
        for name in ("AndroidManifest.xml", "classes.dex", "assets/index.android.bundle", native):
            if name not in names or not archive.getinfo(name).file_size:
                sys.exit(f"Missing mobile APK content: {name}")
        # Other ABIs can have stray dependencies. Check the app's own 64-bit ELF.
        with archive.open(native) as library:
            header = library.read(20)
            if (not header.startswith(b"\x7fELF\x02\x01")
                    or int.from_bytes(header[18:20], "little") != machine):
                sys.exit(f"Expected a {abi} mobile native library")

    aapt = os.environ.get("JESUSOS_AAPT2")
    if not aapt:
        home = os.environ.get("ANDROID_HOME")
        if not home:
            sys.exit("Set ANDROID_HOME for Build Tools 35.0.0 or JESUSOS_AAPT2 for JesusMobile")
        aapt = Path(home) / "build-tools/35.0.0/aapt2"
    manifest = subprocess.check_output(
        [aapt, "dump", "xmltree", apk, "--file", "AndroidManifest.xml"], text=True
    )
    if (re.findall(r'^\s*A: package="([^"]+)"', manifest, re.M) != ["org.jesusos.mobile"]
            or not re.search(r"^\s*E: application\b", manifest, re.M)
            or re.search(r"^\s*E: instrumentation\b|^\s*A: .*:sharedUserId\(", manifest, re.M)
            or re.search(r"^\s*A: .*:(?:debuggable|testOnly)\([^)]+\)=(?!false$)", manifest, re.M)):
        sys.exit("Expected the org.jesusos.mobile release application")


def stage(module, target):
    abi, machine, certificate = TARGETS[target]
    module.mkdir()
    apk = module / "JesusMobile.apk"
    copy_apk(apk)
    check_apk(apk, abi, machine)
    (module / "Android.bp").write_text(f'''android_app_import {{
    name: "JesusMobile",
    apk: "JesusMobile.apk",
    product_specific: true,
    certificate: "{certificate}",
    strip_unused_jni_arch: true,
    optional_uses_libs: [
        "androidx.camera.extensions.impl",
        "androidx.window.extensions",
        "androidx.window.sidecar",
    ],
}}
''')


if __name__ == "__main__":
    try:
        stage(Path(sys.argv[1]), sys.argv[2])
    except (OSError, BadZipFile, subprocess.CalledProcessError) as error:
        sys.exit(f"Cannot stage JesusMobile: {error}")
