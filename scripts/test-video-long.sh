#!/usr/bin/env bash
# Synthetic container tests. Neither benchmark represents a phone recording.
set -euo pipefail
cd "$(dirname "$0")"
dir=$(mktemp -d)
trap 'rm -f "$dir/long.mp4" "$dir/uhd.mp4"; rmdir "$dir"' EXIT
ffmpeg -nostdin -v error -f lavfi -i 'color=c=gray:s=160x90:r=30' -f lavfi \
  -i 'anoisesrc=amplitude=0.03:seed=51:sample_rate=16000' -t 1200 -threads 2 \
  -c:v libx264 -preset ultrafast -c:a aac -b:a 32k "$dir/long.mp4"
python3 check-video.py "$dir/long.mp4" --orientation landscape --fps 30 --strict-cadence --min-duration 1200 --require-audio
ffmpeg -nostdin -v error -f lavfi -i 'color=c=blue:s=3840x2160:r=60' -t 2 -threads 2 \
  -c:v libx264 -preset ultrafast "$dir/uhd.mp4"
python3 check-video.py "$dir/uhd.mp4" --orientation landscape --fps 60 --strict-cadence --size 3840x2160
