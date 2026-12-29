"""Validate 64-bit Android ELF load segments and all packaged landmark models."""
import hashlib
import struct
import sys
from pathlib import Path
from zipfile import ZipFile

PAGE = 16384


def check_library(source, name):
    # Android arm64 and x86_64 both use little-endian ELF64.
    header = source.read(64)
    if header[:6] != b"\x7fELF\x02\x01":
        raise ValueError(f"{name}: expected a little-endian ELF64 library")
    offset = struct.unpack_from("<Q", header, 32)[0]
    size, count = struct.unpack_from("<HH", header, 54)
    source.seek(offset)
    loads = 0
    for _ in range(count):
        kind, _, pos, address, _, _, _, align = struct.unpack_from("<II6Q", source.read(size))
        if kind == 1:  # PT_LOAD
            loads += 1
            if align < PAGE or (pos - address) % PAGE:
                raise ValueError(f"{name}: PT_LOAD is not aligned for 16 KiB pages")
    if not loads:
        raise ValueError(f"{name}: no PT_LOAD segments")


def verify(apk, *models):
    with ZipFile(apk) as package:
        for model in models:
            source_model = Path(model)
            if hashlib.sha256(package.read(f"assets/{source_model.name}")).digest() != hashlib.sha256(source_model.read_bytes()).digest():
                raise ValueError(f"Packaged {source_model.name} does not match the verified source")
        libraries = [name for name in package.namelist()
                     if name.startswith(("lib/arm64-v8a/", "lib/x86_64/")) and name.endswith(".so")]
        if not any(name.startswith("lib/arm64-v8a/") for name in libraries):
            raise ValueError("No ARM64 libraries")
        for name in libraries:
            with package.open(name) as source:
                check_library(source, name)
        print(f"16 KiB ELF alignment OK: {len(libraries)} libraries. Packaged landmark models OK.")


if __name__ == "__main__":
    verify(sys.argv[1], *sys.argv[2:])
