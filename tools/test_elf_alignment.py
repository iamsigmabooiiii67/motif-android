"""Exercise the release checker with small, in-memory ELF and ZIP fixtures."""

import io
import struct
import subprocess
import sys
import unittest
import warnings
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

CHECKER = Path(__file__).with_name("elf_alignment.py")


def elf(*alignments: int, elf32: bool = False) -> bytes:
    ident = b"\x7fELF" + bytes((1 if elf32 else 2, 1, 1))
    if elf32:
        header = struct.pack(
            "<16sHH5I6H", ident, 3, 3, 1, 0, 52, 0, 0, 52, 32, len(alignments), 0, 0, 0
        )
        return header + b"".join(
            struct.pack("<8I", 1, 0, 0, 0, 52, 52, 5, align) for align in alignments
        )
    header = struct.pack(
        "<16sHHI3QI6H", ident, 3, 62, 1, 0, 64, 0, 0, 64, 56, len(alignments), 0, 0, 0
    )
    return header + b"".join(
        struct.pack("<II6Q", 1, 5, 0, 0, 0, 64, 64, align) for align in alignments
    )


def archive(*entries: tuple[str, bytes]) -> bytes:
    data = io.BytesIO()
    with ZipFile(data, "w", ZIP_DEFLATED) as package:
        for name, contents in entries:
            package.writestr(name, contents)
    return data.getvalue()


def run_checker(*paths: Path) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, CHECKER, *paths], capture_output=True, text=True
    )


class AlignmentTest(unittest.TestCase):
    def setUp(self) -> None:
        root = Path(self.enterContext(TemporaryDirectory()))
        self.apk = root / "player.apk"
        self.aab = root / "player.aab"

    def assert_rejected(self, contents: bytes, *details: str) -> None:
        self.aab.write_bytes(contents)
        result = run_checker(self.aab)
        self.assertEqual(result.returncode, 1, result)
        self.assertNotIn("Traceback", result.stderr)
        for detail in (self.aab.name, *details):
            self.assertIn(detail, result.stderr)

    def test_counts_direct_and_nested_libraries_per_package(self) -> None:
        nested = archive(("python/module.so", elf(65536)))
        self.apk.write_bytes(
            archive(
                ("lib/x86/lib.so", elf(65536, 16384, elf32=True)),
                ("assets/chaquopy/stdlib.imy", nested),
                ("assets/chaquopy/empty.imy", archive()),
            )
        )
        self.aab.write_bytes(archive(("base/assets/chaquopy/stdlib.imy", nested)))
        result = run_checker(self.apk, self.aab)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(
            "player.apk: 2 libraries, smallest PT_LOAD alignment: 16384 bytes", result.stdout
        )
        self.assertIn(
            "player.aab: 1 library, smallest PT_LOAD alignment: 65536 bytes", result.stdout
        )

    def test_checks_every_load_segment_in_nested_library(self) -> None:
        name = "base/assets/chaquopy/stdlib.imy"
        for align in (0, 4096, 24576):
            with self.subTest(align=align):
                nested = archive(("python/module.so", elf(16384, align)))
                self.assert_rejected(
                    archive(("base/lib/good.so", elf(16384)), (name, nested)),
                    f"{name}!python/module.so",
                    f"alignment {align}",
                    "16384",
                )

    def test_duplicate_name_cannot_hide_earlier_bad_elf32(self) -> None:
        with warnings.catch_warnings():
            warnings.filterwarnings("ignore", "Duplicate name:")
            contents = archive(("lib.so", elf(4096, elf32=True)), ("lib.so", elf(16384)))
        self.assert_rejected(contents, "lib.so", "4096")

    def test_malformed_elf(self) -> None:
        for offset, fmt, value, error in (
            (4, "B", 3, "ELF32 or ELF64"),
            (5, "B", 2, "little-endian"),
            (32, "Q", 16, "out of bounds"),
            (52, "H", 52, "header size"),
            (54, "H", 0, "header size"),
            (56, "H", 2, "out of bounds"),
            (64, "I", 4, "no PT_LOAD"),
            (72, "Q", 16384, "file bounds"),
            (80, "Q", 4096, "offset and address"),
            (104, "Q", 1, "segment size"),
        ):
            with self.subTest(offset=offset):
                data = bytearray(elf(16384))
                struct.pack_into("<" + fmt, data, offset, value)
                self.assert_rejected(
                    archive(("broken.so", bytes(data))), "broken.so", error
                )

    def test_truncated_elf_and_corrupt_archive_name_the_entry(self) -> None:
        name = "base/assets/chaquopy/modules.imy"
        nested = archive(("bad.so", elf(16384, elf32=True)[:40]))
        self.assert_rejected(archive((name, nested)), f"{name}!bad.so", "truncated ELF")
        self.assert_rejected(
            archive(("good.so", elf(16384)), (name, b"broken")), name, "zip"
        )

    def test_requires_native_libraries(self) -> None:
        self.assert_rejected(archive(("classes.dex", b"")), "no native libraries")

    def test_missing_and_invalid_packages_fail_the_batch(self) -> None:
        self.aab.write_bytes(b"not a bundle")
        valid = self.apk.with_name("porter.apk")
        valid.write_bytes(archive(("lib.so", elf(16384))))
        result = run_checker(self.apk, self.aab, valid)
        self.assertEqual(result.returncode, 1)
        self.assertIn(self.apk.name, result.stderr)
        self.assertIn(self.aab.name, result.stderr)
        self.assertNotIn("Traceback", result.stderr)
        self.assertIn(valid.name, result.stdout)


if __name__ == "__main__":
    unittest.main()
