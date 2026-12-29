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


def check(path):
    with path.open("rb") as src, tempfile.TemporaryDirectory() as folder:
        if src.read(4) != bytes.fromhex("ffd8ffe1"):
            raise ValueError("missing JPEG signature or FrameGuide XMP")
        length = int.from_bytes(src.read(2), "big")
        if length < 3:
            raise ValueError("invalid XMP length")
        packet = src.read(length - 2).split(bytes(1), 1)
        if len(packet) != 2:
            raise ValueError("missing XMP packet")
        root = ElementTree.fromstring(packet[1])
        attrs = root.find(".//{*}Description")
        items = root.findall(".//{*}Item")
        if attrs is None or attrs.get(CAMERA+"MotionPhoto") != "1" or len(items) != 2:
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
        if not 0 < pts < result["duration"]*1e6 or pts != int(attrs.attrib[CAMERA+"MicroVideoPresentationTimestampUs"]):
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
