"""Install pinned offline payloads in a private vendor/extra staging tree.

Preserve the embedded Bun executable and its offsets. Only rewrite the ELF
interpreter path to point to the copy of glibc in the read-only product image.
JESUSOS_ARCH selects x86_64 (default) or arm64 inputs, helpers and pins.
"""
from pathlib import Path
import hashlib
import json
import os
import shutil
import struct
import sys

X86_PINS = {
    "t3": "50835c62e81c30aa7b340d45792f1a5c91dfb29b188db2f5bb3f67505f884193",
    "codex": "046cfe6da4cb02263537141873d63f8a7b457062aabc4a47d99a08c37ccec51b",
    "codex-code-mode-host": "9bfdaf2e6b076332cef23bc463e7546688400a5cb2ea9ccce45d31c0be907012",
    "rg": "a60f4ad2206cb0234c077d9789231fd8a0f9895ff2e2dbbb3d2c944dc14b2613",
    "codex-resources/bwrap": "91a245ea678a7ae642f383a22576c3c476d0d6d3e2321a553f3ed8d4d487ed74",
}
ARM_PINS = {
    "t3": "71dae9314ebcb88f36ca30e4a9aa9cc2d9420b259ff679a2939bf5042cb5f16f",
    "codex": "d18547f82cd1c96d6610efd397cf313a64da3803bc2ee037fe20002ff65d624e",
    "codex-code-mode-host": "5b04ca9d454276596cfe9eae0b86122f6ce48cf999162dd72de374df59745773",
    "rg": "f2d163ba909715818890c754b4faef6cff0d67025b503577a4700f8177b8dc12",
    "codex-resources/bwrap": "57eb29cd8959f47ebf021e5fce49f1a154f60e8a8470f6f17a7226d32d044115",
}
# ELF machine, original interpreter, Debian library directory, executables, inventory
MACHINE, INTERP, LIBS, EXECUTABLES, PINS = {
    "x86_64": (62, b"/lib64/ld-linux-x86-64.so.2\0", "x86_64-linux-gnu", X86_PINS, "product.sha256"),
    "arm64": (183, b"/lib/ld-linux-aarch64.so.1\0", "aarch64-linux-gnu", ARM_PINS, "product.arm64.sha256"),
}[ARCH := os.environ.get("JESUSOS_ARCH", "x86_64")]

root, out, helpers = map(Path, sys.argv[1:])
out.mkdir(mode=0o700)
sources, targets = [], []


def add(source, target, interp=False):
    name = f"asset{len(sources):05d}"
    dest = out / name
    if not source.is_file() or source.is_symlink() or target in targets:
        raise ValueError(target)
    shutil.copyfile(source, dest)
    dest.chmod(0o600)
    if interp:
        with dest.open("r+b") as f:
            elf = f.read(64)
            if elf[:6] != b"\x7fELF\x02\x01" or elf[18:20] != struct.pack("<H", MACHINE):
                raise ValueError(f"expected {ARCH} ELF")
            offset = struct.unpack_from("<Q", elf, 32)[0]
            size, count = struct.unpack_from("<HH", elf, 54)
            headers = [os.pread(f.fileno(), size, offset + size * i) for i in range(count)]
            (header,) = [h for h in headers if struct.unpack_from("<I", h)[0] == 3]
            pos = struct.unpack_from("<Q", header, 8)[0]
            length = struct.unpack_from("<Q", header, 32)[0]
            if os.pread(f.fileno(), length, pos) != INTERP:
                raise ValueError("unexpected PT_INTERP")
            os.pwrite(f.fileno(), b"/product/bin/jos/ld.so\0".ljust(length, b"\0"), pos)
    sources.append(name)
    targets.append(target)


binaries = root / "bin"
for name, expected in EXECUTABLES.items():
    path = binaries / name
    with path.open("rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != expected:
            raise ValueError(name)
    add(path, name, name == "t3")
lib = (root / "base/usr/lib" / LIBS).resolve()
for name in [os.path.basename(INTERP[:-1].decode()), "libdl.so.2", "libm.so.6", "libstdc++.so.6",
             "libgcc_s.so.1", "libpthread.so.0", "librt.so.1", "libutil.so.1", "libc.so.6"]:
    src = (lib / name).resolve(strict=True)
    if src.parent != lib:
        raise ValueError(name)
    add(src, "ld.so" if name.startswith("ld-") else name)
add(binaries / "lib/libatomic.so.1", "libatomic.so.1")

for package in ["@ff-labs", "@koromix", "@yuuang", "node-pty", "ffi-rs", "koffi", "undici"]:
    module = binaries / "node_modules" / package
    if not module.is_dir() or module.is_symlink():
        raise ValueError(package)
    for src in sorted(module.rglob("*")):
        if src.is_file() and src.name.endswith((".js", ".cjs", ".mjs", ".json", ".node", ".so")):
            add(src, str(src.relative_to(binaries)))

add(Path(__file__).with_name("T3-LICENSE"), "T3-LICENSE")

# T3 serves the web client from "client" beside its executable. Keep every file:
# .vite/manifest.json selects immutable caching, and the notices must ship too.
client = binaries / "client"
if not client.is_dir() or client.is_symlink():
    raise ValueError("client")
for src in sorted(client.rglob("*")):
    if src.is_symlink() or not (src.is_dir() or src.is_file()):
        raise ValueError(str(src.relative_to(binaries)))
    if src.is_file():
        add(src, str(src.relative_to(binaries)))

# Verify the entire original web client before adapting the phone's staged copy.
pins = Path(__file__).with_name(PINS).read_text().splitlines()
actual = []
for target, source in sorted(zip(targets, sources)):
    with (out / source).open("rb") as f:
        actual.append(hashlib.file_digest(f, "sha256").hexdigest() + "  " + target)
if actual != pins:
    raise ValueError("Unexpected product dependency or content")

# In 0.1.18 the sidebar preference also redirects *direct* links to the home
# screen. Let Open chat and History reach a Quick Chat while leaving sidebar
# filtering and all other hidden threads alone. Recheck on every T3 upgrade.
view = out / sources[targets.index("client/assets/ChatView-C7QGXF8Z.js")]
original = view.read_bytes()
redirect = b"B=p!==null&&P.has(tu(p)),ee="
exception = (b'B=p!==null&&P.has(tu(p))&&!(m?.source?.tags?.length===1&&'
             b'm.source.tags[0]==="jesusos-quick-chat"&&m.archivedAt===null&&'
             b'm.deletedAt===null&&m.lineage.relationshipToParent!=="subagent"),ee=')
adapted = original.replace(redirect, exception)
if original.count(redirect) != 1 or hashlib.sha256(adapted).hexdigest() != (
        "cde193cea49712eac2cee357d7c8b8b1b25e3cd39cbce464ce8b8f5e76829640"):
    raise ValueError("Unexpected Quick Chat route")
view.write_bytes(adapted)

for name in ("jesusd", "t3bridge", "phone-mcp"):
    # A helper left at the default GOARCH would only fail on the device.
    with (helpers / name).open("rb") as f:
        header = f.read(20)
    if ARCH != "x86_64" and (header[:6] != b"\x7fELF\x02\x01" or header[18:] != struct.pack("<H", MACHINE)):
        raise ValueError(f"{name}: expected {ARCH} ELF")
    add(helpers / name, name)

# Soong names intermediate outputs by basename, even with nested dsts.
# Keep each package directory in its own module to avoid collisions.
groups = {}
for source, target in zip(sources, targets):
    parent, name = os.path.split(target)
    groups.setdefault(parent, []).append((source, name))
with (out / "Android.bp").open("x") as bp:
    shutil.copyfile(Path(__file__).with_name("peer_guard.c"), out / "peer_guard.c")
    (out / "peer_guard.c").chmod(0o600)
    bp.write("""cc_binary {
    name: "jesus-peer-guard",
    product_specific: true,
    relative_install_path: "jos",
    srcs: ["peer_guard.c"],
    shared_libs: ["libsqlite"],
    compile_multilib: "64",
}
""")
    names = ["JesusRuntime"] + [f"JesusRuntimePart{i}" for i in range(1, len(groups))]
    for module, (parent, files) in zip(names, groups.items()):
        bp.write("prebuilt_bin {\n")
        bp.write(f'    name: "{module}",\n    product_specific: true,\n')
        directory = str(Path("jos") / parent)
        bp.write(f'    relative_install_path: "{directory}",\n')
        if not parent:
            bp.write('    init_rc: ["jesusd.rc"],\n')
            bp.write("    required: " + json.dumps(["jesus-peer-guard", *names[1:]]) + ",\n")
        for prop, items in zip(["srcs", "dsts"], zip(*files)):
            bp.write(f"    {prop}: [\n")
            for item in items:
                bp.write("        " + json.dumps(item) + ",\n")
            bp.write("    ],\n")
        bp.write("}\n")
