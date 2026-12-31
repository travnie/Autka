#!/usr/bin/env python3
"""Fail if packaged native libraries are not 16 KB page-size compliant.

Checks every .apk/.aab under the given paths (files or directories):

- only 64-bit ABIs (arm64-v8a, x86_64) may be packaged; the abiFilters in
  app/build.gradle.kts keep MapLibre's 4 KB-aligned 32-bit copies out;
- every 64-bit .so must have all ELF PT_LOAD segments aligned to at least
  16 KB (p_align >= 0x4000), which is what Play checks for 16 KB devices;
- a PT_GNU_RELRO segment must end 16 KB-aligned or fill the tail of its
  containing PT_LOAD, otherwise the linker can mark adjacent writable data
  read-only on 16 KB devices and crash the app;
- stored (uncompressed) .so entries in an APK must start on a 16 KB zip
  boundary (AGP >= 8.5.1 does this; verified here so it stays true).

An artifact with no 64-bit .so at all also fails: this app always ships
MapLibre, so an empty result means the check looked at the wrong artifact,
not that everything is fine.

Usage: check_16kb_alignment.py <apk|aab|directory> [...]
Exit code 0 = compliant, 1 = violations found, 2 = nothing to check.
"""

from __future__ import annotations

import struct
import sys
import zipfile
from pathlib import Path

PAGE_16K = 0x4000
ALLOWED_ABIS = {"arm64-v8a", "x86_64"}
PT_LOAD = 1
PT_GNU_RELRO = 0x6474E552


def elf_violations(name: str, data: bytes) -> list[str]:
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] != 2:
        return [f"{name}: not a 64-bit ELF file"]
    endian = "<" if data[5] == 1 else ">"
    try:
        e_phoff = struct.unpack_from(endian + "Q", data, 32)[0]
        e_phentsize, e_phnum = struct.unpack_from(endian + "HH", data, 54)
    except struct.error:
        return [f"{name}: truncated ELF header"]
    loads = []  # (vaddr, memsz, align)
    relro = None  # (vaddr, memsz)
    problems = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        try:
            p_type, _flags = struct.unpack_from(endian + "II", data, off)
            _offset, p_vaddr, _paddr, _filesz, p_memsz, p_align = struct.unpack_from(
                endian + "QQQQQQ", data, off + 8
            )
        except struct.error:
            problems.append(f"{name}: truncated ELF program headers")
            break
        if p_type == PT_LOAD:
            loads.append((p_vaddr, p_memsz, p_align))
            if p_align < PAGE_16K:
                problems.append(
                    f"{name}: PT_LOAD align {p_align:#x} < 0x4000 (not 16 KB-aligned)"
                )
        elif p_type == PT_GNU_RELRO:
            relro = (p_vaddr, p_memsz)
    if not loads:
        problems.append(f"{name}: no PT_LOAD segments")
    if relro is not None:
        relro_end = relro[0] + relro[1]
        fills_tail = any(
            vaddr <= relro[0] and vaddr + memsz == relro_end
            for vaddr, memsz, _align in loads
        )
        if relro_end % PAGE_16K != 0 and not fills_tail:
            problems.append(
                f"{name}: PT_GNU_RELRO ends at {relro_end:#x}, not 16 KB-aligned "
                "and writable data follows it in the same PT_LOAD"
            )
    return problems


def stored_data_offset(path: Path, info: zipfile.ZipInfo) -> int | None:
    """Offset of the entry's data in the zip file, or None if not stored."""
    if info.compress_type != zipfile.ZIP_STORED:
        return None
    with open(path, "rb") as fh:
        fh.seek(info.header_offset)
        header = fh.read(30)
    if len(header) < 30 or header[:4] != b"PK\x03\x04":
        return None
    name_len, extra_len = struct.unpack_from("<HH", header, 26)
    return info.header_offset + 30 + name_len + extra_len


def check_artifact(path: Path) -> list[str]:
    problems = []
    checked = 0
    with zipfile.ZipFile(path) as zf:
        for info in zf.infolist():
            parts = info.filename.split("/")
            # APK: lib/<abi>/<name>.so; AAB: base/lib/<abi>/<name>.so
            if len(parts) < 3 or parts[-3] != "lib" or not parts[-1].endswith(".so"):
                continue
            abi = parts[-2]
            label = f"{path.name}:{info.filename}"
            if abi not in ALLOWED_ABIS:
                problems.append(f"{label}: 32-bit ABI packaged (abiFilters regression?)")
                continue
            checked += 1
            problems += elf_violations(label, zf.read(info))
            # Zip offsets only matter in an APK, where the .so is mapped in
            # place. An AAB is repackaged by Play/bundletool, which aligns
            # generated APKs per BundleConfig (AGP defaults to 16 KB), so an
            # AAB entry offset says nothing about the installed artifact.
            data_offset = (
                stored_data_offset(path, info) if path.suffix == ".apk" else None
            )
            if data_offset is not None and data_offset % PAGE_16K != 0:
                problems.append(
                    f"{label}: stored .so starts at zip offset {data_offset}, "
                    "not on a 16 KB boundary"
                )
    if checked == 0:
        problems.append(f"{path.name}: no 64-bit .so found; refusing to pass vacuously")
    else:
        print(f"{path.name}: checked {checked} 64-bit .so file(s)")
    return problems


def collect_artifacts(args: list[str]) -> list[Path]:
    artifacts = []
    for arg in args:
        path = Path(arg)
        if path.is_dir():
            artifacts += sorted(path.rglob("*.apk")) + sorted(path.rglob("*.aab"))
        elif path.suffix in (".apk", ".aab"):
            artifacts.append(path)
    return artifacts


def main(argv: list[str]) -> int:
    artifacts = collect_artifacts(argv[1:])
    if not artifacts:
        print("check_16kb_alignment: no .apk/.aab found to check", file=sys.stderr)
        return 2
    problems = []
    for artifact in artifacts:
        problems += check_artifact(artifact)
    if problems:
        print("16 KB alignment check FAILED:", file=sys.stderr)
        for problem in problems:
            print(f"  - {problem}", file=sys.stderr)
        return 1
    print("16 KB alignment check passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
