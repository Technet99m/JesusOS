"""Extract the unique IN2023 overlay from a matching Android DT table."""

import struct
import subprocess
import sys
from pathlib import Path


def extract(source, output):
    data = source.read_bytes()
    magic, total, header, stride, count, start, _, version = struct.unpack_from(
        ">8I", data
    )
    if not (
        magic == 0xD7B7AB1E
        and version in (0, 1)
        and stride >= 32
        and 32 <= header <= start <= start + stride * count <= total <= len(data)
    ):
        raise ValueError("Invalid DT table")
    matches = []
    for index in range(count):
        size, offset = struct.unpack_from(">II", data, start + index * stride)
        if offset < start + count * stride or offset + size > total:
            raise ValueError("Invalid DT entry")
        candidate = output.with_suffix(f".{index}.dtbo")
        candidate.write_bytes(data[offset : offset + size])

        def cells(key, candidate=candidate):
            return subprocess.check_output(
                ["fdtget", "-tx", str(candidate), "/", key], text=True
            ).split()

        if cells("oplus,dtsi_no") == ["4d63"] and cells("oplus,pcb_range") == [
            "0",
            "38",
        ]:
            matches.append(candidate)
    if len(matches) != 1:
        raise ValueError("Expected a unique IN2023 overlay")
    print("Using", matches[0].name)
    output.write_bytes(matches[0].read_bytes())


if __name__ == "__main__":
    extract(*map(Path, sys.argv[1:]))
