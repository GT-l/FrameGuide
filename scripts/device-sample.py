"""Read FrameGuide process and window counters over USB. Never collect photos or reset counters."""
import argparse
import csv
import re
import subprocess
import sys
import time

PACKAGE = "com.frameguide"


def number(text, pattern):
    match = re.search(pattern, text, re.MULTILINE)
    return int(match[1]) if match else None


def counters(gfx):
    start = number(gfx, r"^\s*Stats since:\s*(\d+)")
    frames = number(gfx, r"^\s*Total frames rendered:\s*(\d+)")
    jank = number(gfx, r"^\s*Janky frames:\s*(\d+)")
    if None not in (start, frames, jank) and jank <= frames:
        return start, frames, jank


def delta(previous, current):
    if not previous or not current or current[0] != previous[0]:
        return None, None
    frames = current[1] - previous[1]
    jank = current[2] - previous[2]
    return (frames, jank) if 0 <= jank <= frames else (None, None)


def pss_kib(memory):
    pss = number(memory, r"^\s*TOTAL PSS:\s*(\d+)")
    return pss if pss is not None else number(memory, r"^\s*TOTAL\s+(\d+)\s+")


def run(adb, duration, period):
    def read(*args):
        proc = subprocess.run([adb, "-d", "shell", *args], capture_output=True, text=True, timeout=10)
        return proc.stdout if proc.returncode == 0 else ""

    writer = csv.writer(sys.stdout)
    writer.writerow(["elapsed_s", "pss_kib", "threads", "window_frames", "janky_frames"])
    started = time.monotonic()
    previous = None
    identity = None
    while True:
        before = time.monotonic()
        pid = read("pidof", PACKAGE).strip()
        if not pid.isdecimal():
            raise SystemExit("无法定位照着拍进程，请检查 USB 授权并在前台打开应用。")
        if identity != pid:
            previous = None
            identity = pid
        current = counters(read("dumpsys", "gfxinfo", PACKAGE))
        pss = pss_kib(read("dumpsys", "meminfo", PACKAGE))
        threads = number(read("cat", "/proc/" + pid + "/status"), r"^Threads:\s*(\d+)")
        if read("pidof", PACKAGE).strip() != pid:
            raise SystemExit("采集时应用进程发生变化，请重新开始记录。")
        writer.writerow([round(before - started, 3), pss, threads, *delta(previous, current)])
        sys.stdout.flush()
        previous = current
        if time.monotonic() - started >= duration:
            break
        time.sleep(max(0, period - (time.monotonic() - before)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--seconds", type=int, default=60)
    parser.add_argument("--period", type=int, default=5)
    options = parser.parse_args()
    if not 1 <= options.seconds <= 7200 or not 2 <= options.period <= 60:
        parser.error("采集时长 1–7200 秒，采样间隔 2–60 秒。")
    try:
        run(options.adb, options.seconds, options.period)
    except (OSError, subprocess.TimeoutExpired):
        sys.exit("无法执行 ADB 或读取超时，请检查工具路径和 USB 连接。")
