"""Produce a bounded, exact APK delta. Never unpack, modify or re-sign an APK."""
import argparse
import gzip
import hashlib
import json
import mmap
from pathlib import Path
import re
import struct
import zipfile

VERSION = re.compile(r"[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5}")
MAX = 512 * 1024 * 1024
MAGIC = b"FGD1"
CHUNK = 128 * 1024


def digest(path):
    with path.open("rb") as stream:
        sha = hashlib.sha256()
        while block := stream.read(CHUNK):
            sha.update(block)
        return "sha256:" + sha.hexdigest()


def spans(path, data):
    # Use raw compressed payloads, preserving ZIP metadata, alignment and signing blocks literally.
    with zipfile.ZipFile(path) as apk:
        for entry in apk.infolist():
            if entry.compress_size < 1024:
                continue
            offset = entry.header_offset
            name, extra = struct.unpack_from("<HH", data, offset + 26)
            start = offset + 30 + name + extra
            end = start + entry.compress_size
            if not 0 <= start < end <= len(data):
                raise ValueError("Invalid ZIP range")
            yield start, end, (entry.filename, entry.compress_size, entry.CRC)


def generate(base, target, patch):
    with base.open("rb") as a, target.open("rb") as b, \
            mmap.mmap(a.fileno(), 0, access=mmap.ACCESS_READ) as src, \
            mmap.mmap(b.fileno(), 0, access=mmap.ACCESS_READ) as dst, \
            gzip.GzipFile(filename=str(patch), mode="wb", compresslevel=6, mtime=0) as output:
        source = {key: pos for pos, _, key in spans(base, src)}
        output.write(MAGIC)
        cursor = 0

        def literal(end):
            if end > cursor:
                output.write(struct.pack(">i", end - cursor))
                for pos in range(cursor, end, CHUNK):
                    output.write(dst[pos:min(end, pos + CHUNK)])

        for start, end, key in sorted(spans(target, dst)):
            old = source.get(key)
            if old is None or start < cursor:
                continue
            if memoryview(src)[old:old + end - start] != memoryview(dst)[start:end]:
                continue
            literal(start)
            output.write(struct.pack(">iI", start - end, old))
            cursor = end
        literal(len(dst))
        output.write(struct.pack(">i", 0))


def verify(base, target, patch):
    with base.open("rb") as src, target.open("rb") as dst, gzip.open(patch, "rb") as data:
        if data.read(4) != MAGIC:
            raise ValueError("Wrong format")
        for _ in range(65536):
            n, = struct.unpack(">i", data.read(4))
            if n == 0:
                if dst.read(1) or data.read(1):
                    raise ValueError("Length mismatch")
                return
            if n < 0:
                src.seek(struct.unpack(">I", data.read(4))[0])
            left = abs(n)
            while left:
                size = min(CHUNK, left)
                block = (src if n < 0 else data).read(size)
                if len(block) != size or block != dst.read(size):
                    raise ValueError("Reconstructed APK differs")
                left -= size
        raise ValueError("Too many instructions")


def make(target, version, bases, output):
    if len(bases) > 8 or len({v for v, _ in bases}) != len(bases):
        raise ValueError("Too many or duplicate bases")
    if not VERSION.fullmatch(version) or not 1024 <= target.stat().st_size <= MAX:
        raise ValueError("Invalid target")
    output.mkdir(parents=True, exist_ok=True)
    items = []
    for old, base in bases:
        if not VERSION.fullmatch(old) or not 1024 <= base.stat().st_size <= MAX:
            raise ValueError("Invalid source")
        if tuple(map(int, old.split("."))) >= tuple(map(int, version.split("."))):
            raise ValueError("Expected older release")
        patch = output / f"frameguide-from-{old}.fgd"
        generate(base, target, patch)
        verify(base, target, patch)
        size = patch.stat().st_size
        if size * 5 > target.stat().st_size * 4:
            patch.unlink()
            continue
        items.append(dict(fromVersion=old, baseSha=digest(base), patchSize=size, patchSha=digest(patch)))
    body = dict(format=1, toVersion=version, targetSha=digest(target), targetSize=target.stat().st_size, patches=items)
    (output / "frameguide-deltas.json").write_text(json.dumps(body, indent=2)+"\n")
    return body


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", type=Path)
    parser.add_argument("version")
    parser.add_argument("output", type=Path)
    parser.add_argument("bases", nargs="*", help="version=base.apk")
    args = parser.parse_args()
    if len(args.bases) > 8:
        parser.error("At most eight bases")
    pairs = [spec.split("=", 1) for spec in args.bases]
    print(make(args.target, args.version, [(v, Path(p)) for v, p in pairs], args.output))
