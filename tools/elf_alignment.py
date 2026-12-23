"""Check ELF load segment alignment in APKs and AABs, including Chaquopy modules."""

import argparse
import io
import struct
import sys
import zlib
from collections.abc import Iterator
from lzma import LZMAError
from pathlib import Path
from zipfile import BadZipFile, ZipFile

MIN_ALIGNMENT = 16 * 1024
PT_LOAD = 1
CHAQUOPY = ("assets/chaquopy/", "base/assets/chaquopy/")
ZIP_ERRORS = (
    BadZipFile, OSError, EOFError, RuntimeError, UnicodeError, struct.error, zlib.error, LZMAError
)

# Header: e_phoff, e_ehsize, e_phentsize, e_phnum.
# Program header: p_type, p_offset, p_vaddr, p_filesz, p_memsz, p_align.
ELF_FORMATS = {
    1: (struct.Struct("<28xI8xHHH6x"), struct.Struct("<III4xII4xI")),
    2: (struct.Struct("<32xQ12xHHH6x"), struct.Struct("<I4xQQ8xQQQ")),
}


def libraries(archive: ZipFile, prefix: str = "") -> Iterator[tuple[str, bytes]]:
    """Read by ZipInfo because names can occur more than once in a ZIP."""
    for entry in archive.infolist():
        name = entry.filename
        try:
            if name.endswith(".so"):
                yield prefix + name, archive.read(entry)
            elif name.startswith(CHAQUOPY):
                data = archive.read(entry)
                if name.endswith(".imy") or data.startswith(b"PK\x03\x04"):
                    with ZipFile(io.BytesIO(data)) as nested:
                        yield from libraries(nested, prefix + name + "!")
        except ZIP_ERRORS as exc:
            raise ValueError(f"{prefix}{name}: {exc}") from exc


def load_alignment(elf: bytes) -> int:
    """Return the smallest alignment after validating every PT_LOAD segment."""
    if len(elf) < 16 or not elf.startswith(b"\x7fELF"):
        raise ValueError("invalid or truncated ELF header")
    if elf[4] not in ELF_FORMATS or elf[5] != 1:
        raise ValueError("expected little-endian ELF32 or ELF64")
    header, program = ELF_FORMATS[elf[4]]
    if len(elf) < header.size:
        raise ValueError("truncated ELF header")
    base, header_size, size, count = header.unpack_from(elf)
    if header_size != header.size:
        raise ValueError(f"invalid ELF header size {header_size}, expected {header.size}")
    if size != program.size:
        raise ValueError(f"invalid program header size {size}, expected {program.size}")
    if base < header_size or base + count * size > len(elf):
        raise ValueError("program header table out of bounds")

    alignments = []
    for index in range(count):
        pos = base + index * size
        kind, offset, vaddr, filesz, memsz, align = program.unpack_from(elf, pos)
        if kind != PT_LOAD:
            continue
        if filesz > memsz or offset + filesz > len(elf):
            raise ValueError(f"PT_LOAD {index}: invalid segment size or file bounds")
        if align < MIN_ALIGNMENT or align & (align - 1):
            raise ValueError(
                f"PT_LOAD {index}: alignment {align} bytes, expected a power of two "
                f">= {MIN_ALIGNMENT} bytes"
            )
        if offset % align != vaddr % align:
            raise ValueError(f"PT_LOAD {index}: offset and address disagree modulo {align}")
        alignments.append(align)
    if not alignments:
        raise ValueError("no PT_LOAD segments")
    return min(alignments)


def check(path: Path) -> None:
    alignments = []
    errors = []
    with ZipFile(path) as package:
        for name, data in libraries(package):
            try:
                alignments.append(load_alignment(data))
            except ValueError as exc:
                errors.append(f"{name}: {exc}")
    if errors:
        raise ValueError("; ".join(errors))
    if not alignments:
        raise ValueError("no native libraries (.so) found")
    count = len(alignments)
    unit = "library" if count == 1 else "libraries"
    print(f"{path}: {count} {unit}, smallest PT_LOAD alignment: {min(alignments)} bytes")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packages", type=Path, nargs="+")
    status = 0
    for path in parser.parse_args().packages:
        try:
            check(path)
        except (ValueError, *ZIP_ERRORS) as exc:
            reason = exc.strerror if isinstance(exc, OSError) else str(exc)
            print(f"{path}: {reason or exc}", file=sys.stderr)
            status = 1
    return status


if __name__ == "__main__":
    sys.exit(main())
