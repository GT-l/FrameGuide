"""Check a FrameGuide Motion Photo without uploading media. Requires FFmpeg."""
import argparse
import json
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile
from xml.etree import ElementTree

inspect = runpy.run_path(str(Path(__file__).with_name("check-video.py")))["inspect"]
CAMERA = "{http://ns.google.com/photos/1.0/camera/}"
ITEM = "{http://ns.google.com/photos/1.0/container/item/}"
CONTAINER = "{http://ns.google.com/photos/1.0/container/}"
RDF = "{http://www.w3.org/1999/02/22-rdf-syntax-ns#}"
XMP_HEADER = b"http://ns.adobe.com/xap/1.0/\x00"


def xmp_packets(src):
    if src.read(2) != b"\xff\xd8":
        raise ValueError("missing JPEG signature")
    packets = []
    while True:
        if src.read(1) != b"\xff":
            raise ValueError("invalid JPEG header")
        marker = src.read(1)
        while marker == b"\xff":
            marker = src.read(1)
        if marker == b"\xda":
            return packets
        if not marker or marker in (b"\xd8", b"\xd9", b"\0"):
            raise ValueError("missing JPEG scan")
        length = int.from_bytes(src.read(2), "big")
        if length < 2:
            raise ValueError("invalid JPEG segment")
        data = src.read(length - 2)
        if len(data) != length - 2:
            raise ValueError("truncated JPEG header")
        if marker == b"\xe1" and data.startswith(XMP_HEADER):
            packets.append(data[len(XMP_HEADER):])


def check(path):
    with path.open("rb") as src, tempfile.TemporaryDirectory() as folder:
        packets = xmp_packets(src)
        if len(packets) != 1:
            raise ValueError("expected exactly one standard XMP packet")
        root = ElementTree.fromstring(packets[0])
        attrs = next((d for d in root.findall(".//" + RDF + "Description")
                      if d.get(CAMERA + "MotionPhoto") == "1"), None)
        items = [] if attrs is None else attrs.findall(".//" + CONTAINER + "Item")
        if attrs is None or len(items) != 2:
            raise ValueError("invalid motion directory")
        if [i.get(ITEM+"Semantic") for i in items] != ["Primary", "MotionPhoto"]:
            raise ValueError("wrong item order")
        offset = int(attrs.attrib[CAMERA+"MicroVideoOffset"])
        pts = int(attrs.attrib[CAMERA+"MotionPhotoPresentationTimestampUs"])
        if int(items[1].attrib[ITEM+"Length"]) != offset or offset <= 0 or offset >= path.stat().st_size-src.tell():
            raise ValueError("invalid video offset")
        src.seek(-offset-2, 2)
        if src.read(2) != bytes.fromhex("ffd9"):
            raise ValueError("missing JPEG end marker")
        video = Path(folder) / "motion.mp4"
        with video.open("wb") as out:
            shutil.copyfileobj(src,out)
        result = inspect(video, None, motion=True)
        if not (pts == -1 or 0 <= pts < result["duration"]*1e6) or pts != int(attrs.attrib[CAMERA+"MicroVideoPresentationTimestampUs"]):
            raise ValueError("invalid shutter timestamp")
        subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist",
                        "file", "-f", "mjpeg", "-i", str(path), "-frames:v", "1", "-f", "null", "-"], check=True)
        return dict(result, shutter_us=pts)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("photo",type=Path)
    try:
        print(json.dumps(check(parser.parse_args().photo.resolve(strict=True))))
    except (ValueError, KeyError, OSError, ElementTree.ParseError, subprocess.CalledProcessError) as exc:
        raise SystemExit(f"Motion check failed: {exc}")
