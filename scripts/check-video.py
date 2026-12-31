#!/usr/bin/env python3
"""Offline checks for a FrameGuide MP4. Requires ffprobe and ffmpeg."""
import argparse
from collections import deque
import json
import math
from pathlib import Path
import subprocess
import sys


def audio_timing(probe, path, first_video, video_end, motion):
    args = probe + ["-select_streams","a:0","-show_entries","packet=pts_time,duration_time",
                    "-of","compact=p=0",str(path)]
    start = end = None
    gap = 0.0
    with subprocess.Popen(args, stdout=subprocess.PIPE, text=True) as proc:
        try:
            for line in proc.stdout:
                fields = dict(part.split("=",1) for part in line.strip().split("|") if "=" in part)
                if "pts_time" not in fields:
                    continue
                pts = float(fields["pts_time"])
                size = float(fields.get("duration_time",0))
                if not math.isfinite(pts) or not math.isfinite(size) or size <= 0:
                    raise ValueError("invalid audio timestamps")
                if start is None:
                    start = pts
                else:
                    gap = max(gap,abs(pts-end))
                end = pts+size
        except BaseException:
            proc.kill()
            raise
        if proc.wait() or end is None:
            raise ValueError("no audio packet timestamps")
    offsets = (start-first_video,end-video_end)
    # AAC priming and the extra sound at the end of a vendor motion clip are legitimate.
    if max(map(abs,offsets)) > (.5 if motion else .2) or gap > .12:
        raise ValueError(f"audio timing mismatch start/end={offsets}, discontinuity={gap}")
    return dict(audio_start_ms=round(1000*offsets[0],2),audio_end_ms=round(1000*offsets[1],2),
                audio_gap_ms=round(1000*gap,2))


def inspect(path, orientation, audio=False, size=None, fps=None, minimum=0, motion=False, strict=False):
    if strict and fps not in (30,60,120):
        raise ValueError("strict cadence requires --fps 30, 60 or 120")
    # Sliding target-frame windows, not wall-clock buckets. Bound memory independently of clip length.
    window = deque(maxlen=fps+1 if strict else 1)
    slowest = math.inf
    slow_at = None
    gap_at = 0
    probe = ["ffprobe", "-v", "error", "-protocol_whitelist", "file", "-f", "mov"]
    raw = subprocess.check_output(probe + ["-show_streams", "-of", "json", str(path)])
    streams = json.loads(raw)["streams"]
    tracks = [s for s in streams if s["codec_type"] == "audio"]
    if audio is None and motion:
        audio = bool(tracks)
    if audio and len(tracks) != 1:
        raise ValueError("expected one audio track")
    if not audio and tracks:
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
    if min(w, h) <= 0 or (not motion and abs(max(w, h) / min(w, h) - 16/9) > .04):
        raise ValueError(f"unexpected frame dimensions {w}x{h}")
    if size and size != f"{max(w,h)}x{min(w,h)}":
        raise ValueError(f"expected {size}, got {w}x{h}")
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
                elif pts - last > gap:
                    gap, gap_at = pts - last, last - first
                if strict:
                    window.append(pts)
                    if len(window) == fps + 1:
                        speed = fps / (pts - window[0])
                        if speed < slowest:
                            slowest, slow_at = speed, window[0] - first
                last = pts
                frames += 1
        except BaseException:
            proc.kill()
            raise
        if proc.wait() or frames < 2:
            raise ValueError("not enough decodable frames")
    rate = (frames-1)/(last-first)
    duration = (last-first)+1/rate
    if fps and abs(rate-fps) > 1:
        raise ValueError(f"expected {fps}fps, got {rate:.2f}fps")
    if strict:
        if gap * fps > 2.5:
            raise ValueError(f"frame gap {gap*1000:.2f}ms at {gap_at:.3f}s exceeds 2.5 target intervals")
        if slowest < fps * .9:
            raise ValueError(f"slow window {slowest:.2f}fps at {slow_at:.3f}s under 90% of target")
    if duration + .05 < minimum:
        raise ValueError(f"expected at least {minimum}s, got {duration:.2f}s")
    timings = {"max_gap_at_s": round(gap_at,3)}
    if strict:
        timings.update(slowest_window_fps=None if slow_at is None else round(slowest,2),
                       slowest_window_at_s=None if slow_at is None else round(slow_at,3))
    if audio:
        timings.update(audio_timing(probe,path,first,first+duration,motion))
        audio_seconds = float(tracks[0].get("duration", 0))
        if not math.isfinite(audio_seconds) or abs(audio_seconds-duration) > .5:
            raise ValueError("audio/video duration mismatch")
        # 逐块解码为单声道 PCM，排除只有静音轨的空文件，不写入磁盘。
        import array
        peak = 0
        with subprocess.Popen(["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist",
                "file", "-f", "mov", "-i", str(path), "-map", "0:a:0", "-ac", "1", "-ar", "8000",
                "-f", "s16le", "-"], stdout=subprocess.PIPE) as proc:
            while data := proc.stdout.read(65536):
                samples = array.array("h",data)
                if sys.byteorder != "little":
                    samples.byteswap()
                peak = max(peak, max(samples), -min(samples))
            if proc.wait() or peak < 32:
                raise ValueError("silent or undecodable audio")
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-xerror", "-protocol_whitelist",
                    "file", "-f", "mov", "-i", str(path), "-map", "0:v:0", "-f", "null", "-"], check=True)
    return dict(codec=video["codec_name"], width=w, height=h, rotation=rotation,
                frames=frames, fps=round((frames-1)/(last-first), 2),
                max_gap_ms=round(1000*gap, 2), audio=audio, duration=round(duration, 3), **timings)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("video", type=Path)
    parser.add_argument("--orientation", choices=("portrait", "landscape"))
    parser.add_argument("--require-audio", action="store_true")
    parser.add_argument("--size", help="long edge x short edge, e.g. 3840x2160")
    parser.add_argument("--fps", type=int)
    parser.add_argument("--strict-cadence", action="store_true",
                        help="reject long frame gaps and slow windows even if mean fps matches")
    parser.add_argument("--min-duration", type=int, default=0)
    args = parser.parse_args()
    try:
        print(json.dumps(inspect(args.video.resolve(strict=True), args.orientation,
                                 args.require_audio, args.size, args.fps, args.min_duration, strict=args.strict_cadence)))
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as exc:
        sys.exit(f"Video check failed: {exc}")
