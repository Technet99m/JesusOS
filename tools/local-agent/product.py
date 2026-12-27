"""Install pinned offline payloads in a private vendor/extra staging tree.

Preserve the embedded Bun executable and its offsets. Only rewrite the ELF
interpreter path to point to the copy of glibc in the read-only product image.
"""
from pathlib import Path
import hashlib
import json
import os
import shutil
import struct
import sys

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
            if elf[:6] != b"\x7fELF\x02\x01" or elf[18:20] != b">\x00":
                raise ValueError("expected amd64 ELF")
            offset = struct.unpack_from("<Q", elf, 32)[0]
            size, count = struct.unpack_from("<HH", elf, 54)
            headers = [os.pread(f.fileno(), size, offset + size * i) for i in range(count)]
            (header,) = [h for h in headers if struct.unpack_from("<I", h)[0] == 3]
            pos = struct.unpack_from("<Q", header, 8)[0]
            length = struct.unpack_from("<Q", header, 32)[0]
            if os.pread(f.fileno(), length, pos) != b"/lib64/ld-linux-x86-64.so.2\0":
                raise ValueError("unexpected PT_INTERP")
            os.pwrite(f.fileno(), b"/product/bin/jos/ld.so\0".ljust(length, b"\0"), pos)
    sources.append(name)
    targets.append(target)


binaries = root / "bin"
for name, expected in (
    ("t3", "50835c62e81c30aa7b340d45792f1a5c91dfb29b188db2f5bb3f67505f884193"),
    ("codex", "046cfe6da4cb02263537141873d63f8a7b457062aabc4a47d99a08c37ccec51b"),
    ("codex-code-mode-host", "9bfdaf2e6b076332cef23bc463e7546688400a5cb2ea9ccce45d31c0be907012"),
    ("rg", "a60f4ad2206cb0234c077d9789231fd8a0f9895ff2e2dbbb3d2c944dc14b2613"),
    ("codex-resources/bwrap", "91a245ea678a7ae642f383a22576c3c476d0d6d3e2321a553f3ed8d4d487ed74"),
):
    path = binaries / name
    with path.open("rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != expected:
            raise ValueError(name)
    add(path, name, name == "t3")
lib = (root / "base/usr/lib/x86_64-linux-gnu").resolve()
for name in ["ld-linux-x86-64.so.2", "libdl.so.2", "libm.so.6", "libstdc++.so.6",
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

# Check the installed bytes, including all native libraries, JS dependencies and
# the web client.
pins = Path(__file__).with_name("product.sha256").read_text().splitlines()
actual = []
for target, source in sorted(zip(targets, sources)):
    with (out / source).open("rb") as f:
        actual.append(hashlib.file_digest(f, "sha256").hexdigest() + "  " + target)
if actual != pins:
    raise ValueError("Unexpected product dependency or content")

for name in ("jesusd", "t3bridge", "phone-mcp"):
    add(helpers / name, name)

# Soong names intermediate outputs by basename, even with nested dsts.
# Keep each package directory in its own module to avoid collisions.
groups = {}
for source, target in zip(sources, targets):
    parent, name = os.path.split(target)
    groups.setdefault(parent, []).append((source, name))
with (out / "Android.bp").open("x") as bp:
    names = ["JesusRuntime"] + [f"JesusRuntimePart{i}" for i in range(1, len(groups))]
    for module, (parent, files) in zip(names, groups.items()):
        bp.write("prebuilt_bin {\n")
        bp.write(f'    name: "{module}",\n    product_specific: true,\n')
        directory = str(Path("jos") / parent)
        bp.write(f'    relative_install_path: "{directory}",\n')
        if not parent:
            bp.write('    init_rc: ["jesusd.rc"],\n')
            bp.write("    required: " + json.dumps(names[1:]) + ",\n")
        for prop, items in zip(["srcs", "dsts"], zip(*files)):
            bp.write(f"    {prop}: [\n")
            for item in items:
                bp.write("        " + json.dumps(item) + ",\n")
            bp.write("    ],\n")
        bp.write("}\n")
