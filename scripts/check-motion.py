"""Check a FrameGuide Motion Photo without uploading media. Requires FFmpeg."""
import argparse
import json
from pathlib import Path
import runpy
import subprocess
import tempfile
from xml.etree import ElementTree

inspect = runpy.run_path(str(Path(__file__).with_name("check-video.py")))["inspect"]
OPLUS = "{http://ns.oplus.com/photos/1.0/camera/}"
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


def check(path, require_audio=False):
    with path.open("rb") as src, tempfile.TemporaryDirectory() as folder:
        packets = xmp_packets(src)
        if len(packets) != 1:
            raise ValueError("expected exactly one standard XMP packet")
        root = ElementTree.fromstring(packets[0])
        attrs = next((d for d in root.findall(".//" + RDF + "Description")
                      if d.get(CAMERA + "MotionPhoto") == "1"), None)
        items = [] if attrs is None else attrs.findall(".//" + CONTAINER + "Item")
        semantics = [i.get(ITEM+"Semantic") for i in items]
        olive = semantics == ["Primary", "GainMap", "MotionPhoto"]
        if not olive and semantics != ["Primary", "MotionPhoto"]:
            raise ValueError("invalid motion directory")
        if [i.get(ITEM+"Mime") for i in items] != ["image/jpeg"]*(len(items)-1)+["video/mp4"]:
            raise ValueError("wrong media type")
        offset = int(items[-1].attrib[ITEM+"Length"])
        pts = int(attrs.attrib[CAMERA+"MotionPhotoPresentationTimestampUs"])
        if offset <= 0 or offset >= path.stat().st_size-src.tell():
            raise ValueError("invalid video offset")
        if olive:
            if attrs.get(OPLUS+"OLivePhotoVersion") != "2" or attrs.get(OPLUS+"MotionPhotoOwner") != "oplus":
                raise ValueError("invalid OLive profile")
            video_size = int(attrs.attrib[OPLUS+"VideoLength"])
            if video_size <= 0 or not 0 <= offset-video_size <= 65536:
                raise ValueError("invalid OLive video size")
            stamp = int(attrs.attrib[OPLUS+"MotionPhotoPrimaryPresentationTimestampUs"])
            gain = int(items[1].attrib[ITEM+"Length"])
            if not 4 <= gain <= path.stat().st_size-src.tell()-offset-2:
                raise ValueError("invalid gain map size")
            src.seek(-offset-gain-2,2)
            if src.read(4) != bytes.fromhex("ffd9ffd8"):
                raise ValueError("invalid gain map start")
            src.seek(-offset-min(gain,18),2)
            if not src.read(min(gain,18)).rstrip(bytes(1)).endswith(bytes.fromhex("ffd9")):
                raise ValueError("invalid gain map end")
        else:
            video_size = int(attrs.attrib[CAMERA+"MicroVideoOffset"])
            stamp = int(attrs.attrib[CAMERA+"MicroVideoPresentationTimestampUs"])
            src.seek(-offset-2,2)
            if video_size != offset or src.read(2) != bytes.fromhex("ffd9"):
                raise ValueError("invalid JPEG end or video offset")
        src.seek(-offset,2)
        video = Path(folder) / "motion.mp4"
        with video.open("wb") as out:
            remaining = video_size
            while remaining:
                chunk = src.read(min(remaining,131072))
                if not chunk:
                    raise ValueError("truncated MP4")
                out.write(chunk)
                remaining -= len(chunk)
        if offset > video_size and int.from_bytes(src.read(4),"big") != offset-video_size:
            raise ValueError("invalid vendor trailer length")
        result = inspect(video, None, audio=True if require_audio else None, motion=True)
        if not (pts == -1 or 0 <= pts < result["duration"]*1e6) or pts != stamp:
            raise ValueError("invalid shutter timestamp")
        subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist",
                        "file", "-f", "mjpeg", "-i", str(path), "-frames:v", "1", "-f", "null", "-"], check=True)
        return dict(result, shutter_us=pts, profile="OLive2" if olive else "Google", video_bytes=video_size)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("photo",type=Path)
    parser.add_argument("--require-audio", action="store_true")
    args = parser.parse_args()
    try:
        print(json.dumps(check(args.photo.resolve(strict=True), args.require_audio)))
    except (ValueError, KeyError, OSError, ElementTree.ParseError, subprocess.CalledProcessError) as exc:
        raise SystemExit(f"Motion check failed: {exc}")
