#!/usr/bin/env python3
"""Summarize local FrameGuide diagnostics. No images or device identifiers are required."""
import argparse
import csv
import json
import math
from pathlib import Path
import sys


def report(path):
    duration = 0
    delivered = drawn = 0.0
    peak_thermal = peak_memory = missing = slow = 0
    worst = None
    with path.open(encoding="utf-8-sig", newline="") as stream:
        for i, row in enumerate(csv.DictReader(stream), 2):
            ms = int(row["interval_ms"])
            fps = float(row["analysis_fps"])
            window = float(row["window_fps"])
            pss = int(row["pss_mb"])
            thermal = int(row["thermal"])
            if not (0 < ms and 0 <= fps < math.inf and 0 <= window < math.inf and
                    pss >= 0 and 0 <= thermal <= 6):
                raise ValueError(f"invalid measurements in row {i}")
            if row["p95_ms"] == "":
                missing += ms
            else:
                latency = int(row["p95_ms"])
                if latency < 0:
                    raise ValueError(f"negative latency in row {i}")
                worst = max(latency, worst or 0)
            if fps < 10:
                slow += ms
            duration += ms
            delivered += fps * ms
            drawn += window * ms
            peak_thermal = max(thermal, peak_thermal)
            peak_memory = max(pss, peak_memory)
    if duration == 0:
        raise ValueError("no measurements")
    return dict(sampled_seconds=duration/1000,
                analysis_fps=delivered/duration,
                window_fps=round(drawn/duration, 2),
                seconds_below_10_analysis_fps=slow/1000,
                worst_rolling_analysis_p95_ms=worst,
                seconds_without_p95=missing/1000,
                peak_pss_mb=peak_memory, peak_thermal_status=peak_thermal)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path)
    parser.add_argument("--check-20min", action="store_true", help="Require 20 min, 10 analysis FPS, rolling P95 <= 300 ms")
    args = parser.parse_args()
    try:
        result = report(args.csv)
    except (ValueError, TypeError, KeyError, OSError, csv.Error) as exc:
        sys.exit(f"Invalid diagnostics: {exc}")
    print(json.dumps(result, indent=2))
    if args.check_20min and (result["sampled_seconds"] < 1200 or result["analysis_fps"] < 10 or
                             result["seconds_without_p95"] or result["worst_rolling_analysis_p95_ms"] > 300):
        sys.exit("Duration, analysis FPS or latency requirement not met")
