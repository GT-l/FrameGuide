"""Inspect the actual APK, including compressed ELF files, all models and manifest permissions."""
import argparse
from collections import Counter
import hashlib
from pathlib import Path
import re
import struct
import subprocess
from zipfile import ZipFile, ZIP_STORED, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
# ELF class, e_machine, required page alignment. Android's 16 KiB page support is 64-bit.
ABIS = {"arm64-v8a": (2, 183, 16384), "x86_64": (2, 62, 16384),
        "armeabi-v7a": (1, 40, 4096), "x86": (1, 3, 4096)}
SYSTEM = {"android.permission." + k for k in
          ("CAMERA", "RECORD_AUDIO", "INTERNET", "REQUEST_INSTALL_PACKAGES")}
RECEIVER = "com.frameguide.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"


def check_library(source, name):
    _, abi, _ = name.split("/")
    elf, machine, page = ABIS[abi]
    header = source.read(64)
    if (header[:6] != b"\x7fELF" + bytes([elf, 1]) or
            struct.unpack_from("<H", header, 18)[0] != machine):
        raise ValueError(f"{name}: incorrect ELF class, byte order or architecture")
    if elf == 2:
        offset = struct.unpack_from("<Q", header, 32)[0]
        size, count = struct.unpack_from("<HH", header, 54)
        fmt = "<II6Q"
    else:
        offset = struct.unpack_from("<I", header, 28)[0]
        size, count = struct.unpack_from("<HH", header, 42)
        fmt = "<8I"
    if size != struct.calcsize(fmt):
        raise ValueError(f"{name}: invalid program header size")
    source.seek(offset)
    loads = 0
    for _ in range(count):
        ph = struct.unpack(fmt, source.read(size))
        if ph[0] == 1:
            loads += 1
            pos, address = ph[2:4] if elf == 2 else ph[1:3]
            align = ph[-1]
            if align < page or align & (align - 1) or (pos - address) % align:
                raise ValueError(f"{name}: PT_LOAD alignment below {page} or inconsistent")
    if not loads:
        raise ValueError(f"{name}: no PT_LOAD segments")


def data_offset(stream, info):
    # Data follows the LOCAL filename and extra fields, which can differ from the central directory.
    stream.seek(info.header_offset)
    header = stream.read(30)
    if header[:4] != b"PK\x03\x04":
        raise ValueError(f"{info.filename}: invalid local ZIP header")
    return info.header_offset + 30 + sum(struct.unpack_from("<HH", header, 26))


def models():
    expected = {}
    for line in (ROOT / "scripts/models.sha256").read_text().splitlines():
        sha, relative = line.split()
        path = ROOT / relative
        name = path.relative_to(ROOT / "app/src/main").as_posix()
        if name in expected or hashlib.sha256(path.read_bytes()).hexdigest() != sha:
            raise ValueError(f"{name}: duplicate or incorrect source model digest")
        expected[name] = sha
    actual = {p.relative_to(ROOT / "app/src/main").as_posix()
              for p in (ROOT / "app/src/main/assets").rglob("*.task")}
    if not expected or actual != expected.keys():
        raise ValueError(f"Source model manifest mismatch: {actual ^ expected.keys()}")
    return expected


def verify(apk):
    expected = models()
    with ZipFile(apk) as package, open(apk, "rb") as raw:
        names = package.namelist()
        if len(set(names)) != len(names):
            raise ValueError("Duplicate ZIP entry")
        actual = {n for n in names if n.lower().endswith(".task")}
        if actual != expected.keys():
            raise ValueError(f"Packaged model set mismatch: {actual ^ expected.keys()}")
        for name, digest in expected.items():
            info = package.getinfo(name)
            offset = data_offset(raw, info)
            if info.compress_type != ZIP_STORED or offset % 4:
                raise ValueError(f"{name}: must be stored uncompressed at a 4-byte boundary")
            if hashlib.sha256(package.read(info)).hexdigest() != digest:
                raise ValueError(f"{name}: packaged model digest mismatch")
            print(f"{name}: SHA-256 OK, stored, offset={offset}")
        counts, sizes = Counter(), Counter()
        compressed = 0
        for name in names:
            if not name.startswith("lib/") or not name.endswith(".so"):
                continue
            _, abi, _ = name.split("/")
            if abi not in ABIS:
                raise ValueError(f"{name}: unverified ABI")
            info = package.getinfo(name)
            if info.compress_type == ZIP_DEFLATED:
                compressed += 1
            elif info.compress_type != ZIP_STORED or data_offset(raw, info) % ABIS[abi][2]:
                raise ValueError(f"{name}: unsupported compression or invalid ZIP alignment")
            with package.open(info) as source:
                check_library(source, name)
            counts[abi] += 1
            sizes[abi] += info.compress_size
        for abi in ABIS:
            for lib in ("libmediapipe_tasks_vision_jni.so", "libopencv_java4.so"):
                if f"lib/{abi}/{lib}" not in names:
                    raise ValueError(f"Missing {abi}/{lib}")
            print(f"{abi}: {counts[abi]} ELF libraries, PT_LOAD >= {ABIS[abi][2]}, {sizes[abi]} bytes in ZIP")
        print(f"APK: {Path(apk).stat().st_size} bytes, {compressed}/{sum(counts.values())} native libraries compressed")


def check_permissions(dump, manifest):
    uses = set()
    for line in dump.splitlines():
        if line.strip().startswith("uses-permission"):
            match = re.fullmatch(r"uses-permission[\w-]*:\s+name='([^']+)'(?:\s+.*)?", line.strip())
            if not match:
                raise ValueError(f"Unknown permission format: {line}")
            uses.add(match[1])
    if (uses - {RECEIVER}) != SYSTEM:
        raise ValueError(f"Permission mismatch: {(uses - {RECEIVER}) ^ SYSTEM}")
    if RECEIVER in uses:
        permissions = re.findall(r"(?m)^\s*E: permission [^\n]*\n((?:[ \t]+A: [^\n]*\n)+)", manifest)
        if not any(f'="{RECEIVER}"' in p and re.search(
                r"android:protectionLevel\([^)]*\)=\(type [^)]*\)0x2\s*$", p, re.M) for p in permissions):
            raise ValueError("AndroidX receiver permission must have signature protection")
    print("Permissions verified:", ", ".join(sorted(uses)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt", required=True)
    args = parser.parse_args()
    verify(args.apk)
    def dump(*what):
        return subprocess.check_output([args.aapt, "dump", *what[:1], args.apk, *what[1:]], text=True)
    check_permissions(dump("permissions"), dump("xmltree", "AndroidManifest.xml"))
