#!/usr/bin/env python3
"""Offline checks for a silent FrameGuide MP4. Requires ffprobe and ffmpeg."""
import argparse
import json
import math
from pathlib import Path
import subprocess
import sys


def inspect(path, orientation):
    probe = ["ffprobe", "-v", "error", "-protocol_whitelist", "file", "-f", "mov"]
    raw = subprocess.check_output(probe + ["-show_streams", "-of", "json", str(path)])
    streams = json.loads(raw)["streams"]
    if any(s["codec_type"] == "audio" for s in streams):
        raise ValueError("unexpected audio track")
    videos = [s for s in streams if s["codec_type"] == "video"]
    if len(videos) != 1:
        raise ValueError("expected one video track")
    video = videos[0]
    w, h = video["width"], video["height"]
    rotation = next((item["rotation"] for item in video.get("side_data_list", [])
                     if "rotation" in item), 0)
    if rotation % 90:
        raise ValueError("unexpected display rotation")
    if rotation % 180:
        w, h = h, w
    if min(w, h) <= 0 or abs(max(w, h) / min(w, h) - 16/9) > .04:
        raise ValueError(f"unexpected frame dimensions {w}x{h}")
    actual = "portrait" if h > w else "landscape"
    if orientation and orientation != actual:
        raise ValueError(f"expected {orientation}, got {actual}")
    # Decoder output is in display order even when the encoder uses B frames.
    args = probe + ["-select_streams", "v:0", "-show_entries", "frame=pts_time",
                    "-of", "default=noprint_wrappers=1:nokey=0", str(path)]
    frames, first, last, gap = 0, None, None, 0
    with subprocess.Popen(args, stdout=subprocess.PIPE, text=True) as proc:
        try:
            for row in proc.stdout:
                if not row.startswith("pts_time="):
                    continue
                pts = float(row.split("=", 1)[1])
                if not math.isfinite(pts) or (last is not None and pts <= last):
                    raise ValueError("non-increasing presentation timestamps")
                if first is None:
                    first = pts
                else:
                    gap = max(gap, pts - last)
                last = pts
                frames += 1
        except BaseException:
            proc.kill()
            raise
        if proc.wait() or frames < 2:
            raise ValueError("not enough decodable frames")
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist",
                    "file", "-f", "mov", "-i", str(path), "-map", "0:v:0", "-f", "null", "-"], check=True)
    return dict(codec=video["codec_name"], width=w, height=h, rotation=rotation,
                frames=frames, fps=round((frames-1)/(last-first), 2),
                max_gap_ms=round(1000*gap, 2), audio=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("video", type=Path)
    parser.add_argument("--orientation", choices=("portrait", "landscape"))
    args = parser.parse_args()
    try:
        print(json.dumps(inspect(args.video.resolve(strict=True), args.orientation)))
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as exc:
        sys.exit(f"Video check failed: {exc}")
