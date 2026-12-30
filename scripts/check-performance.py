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
    fields = ("processed_frames", "throttled_frames", "rejected_frames", "worker_total_ms", "model_total_ms")
    processed = throttled = rejected = worker_ms = model_ms = 0
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        columns = set(reader.fieldnames or ())
        has_costs = set(fields).issubset(columns)
        if columns.intersection(fields) and not has_costs:
            raise ValueError("incomplete analysis diagnostics")
        for i, row in enumerate(reader, 2):
            ms = int(row["interval_ms"])
            fps = float(row["analysis_fps"])
            window = float(row["window_fps"])
            pss = int(row["pss_mb"])
            thermal = int(row["thermal"])
            if not (0 < ms and 0 <= fps < math.inf and 0 <= window < math.inf and
                    pss >= 0 and 0 <= thermal <= 6):
                raise ValueError(f"invalid measurements in row {i}")
            if has_costs:
                n, skipped, dropped, work, infer = (int(row[k]) for k in fields)
                if min(n, skipped, dropped, work, infer) < 0 or dropped > n or infer > work:
                    raise ValueError(f"invalid analysis diagnostics in row {i}")
                processed += n
                throttled += skipped
                rejected += dropped
                worker_ms += work
                model_ms += infer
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
    result = dict(sampled_seconds=duration/1000,
                analysis_fps=delivered/duration,
                window_fps=round(drawn/duration, 2),
                seconds_below_10_analysis_fps=slow/1000,
                worst_rolling_analysis_p95_ms=worst,
                seconds_without_p95=missing/1000,
                peak_pss_mb=peak_memory, peak_thermal_status=peak_thermal)
    if has_costs:
        result.update(processed_frames=processed, throttled_frames=throttled, rejected_frames=rejected,
                      mean_worker_ms=round(worker_ms / processed, 2) if processed else None,
                      mean_model_ms=round(model_ms / processed, 2) if processed else None)
    return result


def assess(result, scene, check):
    # CSV has no person labels. The operator identifies the scene when exporting each run.
    if not check or scene == "empty":
        return "record-only"
    if scene != "person":
        raise ValueError("--check-20min requires --scene person or --scene empty")
    if (result["sampled_seconds"] < 1200 or result["analysis_fps"] < 10 or
            result["seconds_without_p95"] or result["worst_rolling_analysis_p95_ms"] > 300):
        return "fail"
    return "pass"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", type=Path)
    parser.add_argument("--scene", choices=("person", "empty"), help="Single person test or empty scene (record only)")
    parser.add_argument("--check-20min", action="store_true", help="Require 20 min, 10 analysis FPS, rolling P95 <= 300 ms")
    args = parser.parse_args()
    try:
        result = report(args.csv)
        result.update(scene=args.scene, t45=assess(result, args.scene, args.check_20min))
    except (ValueError, TypeError, KeyError, OSError, csv.Error) as exc:
        sys.exit(f"Invalid diagnostics: {exc}")
    print(json.dumps(result, indent=2))
    if result["t45"] == "fail":
        sys.exit("Duration, analysis FPS or latency requirement not met")
