"""Check 64-bit ELF load segments in an APK, including bundled Python modules."""

import io
import struct
import sys
from collections.abc import Iterator
from pathlib import Path
from zipfile import ZipFile


def libraries(archive: ZipFile, prefix: str = "") -> Iterator[tuple[str, bytes]]:
    for name in archive.namelist():
        if name.endswith(".so"):
            yield prefix + name, archive.read(name)
        elif name.startswith("assets/chaquopy/"):
            data = archive.read(name)
            if data.startswith(b"PK\x03\x04"):
                with ZipFile(io.BytesIO(data)) as nested:
                    yield from libraries(nested, prefix + name + "!")


def load_alignment(elf: bytes) -> int:
    if not elf.startswith(b"\x7fELF\x02\x01"):
        raise ValueError("Expected 64-bit little-endian ELF")
    base = struct.unpack_from("<Q", elf, 32)[0]
    size, count = struct.unpack_from("<HH", elf, 54)
    return min(
        struct.unpack_from("<Q", elf, i + 48)[0]
        for i in range(base, base + count * size, size)
        if struct.unpack_from("<I", elf, i)[0] == 1
    )


def check(path: Path) -> None:
    with ZipFile(path) as apk:
        entries = {name: load_alignment(data) for name, data in libraries(apk)}
    if not entries:
        raise SystemExit("Expected native libraries in the player APK")
    errors = [name for name, alignment in entries.items() if alignment < 16384]
    if errors:
        raise SystemExit("Insufficient alignment: " + ", ".join(errors))
    print(f"{len(entries)} libraries, smallest PT_LOAD alignment: {min(entries.values())} bytes")


if __name__ == "__main__":
    check(Path(sys.argv[1]))
