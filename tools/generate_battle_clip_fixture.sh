#!/usr/bin/env bash
# Local instrumentation input only; the generated binary is never published.
set -euo pipefail
cd "$(dirname "$0")/.."
out=app/src/androidTest/assets/battle-clip-synthetic.mp4
mkdir -p "$(dirname "$out")"
ffmpeg -v error \
  -f lavfi -i 'testsrc2=size=64x96:rate=10:duration=4' \
  -f lavfi -i 'sine=frequency=600:sample_rate=48000:duration=4' \
  -c:v libx264 -threads 1 -preset ultrafast -g 10 -keyint_min 10 -bf 0 -pix_fmt yuv420p \
  -c:a aac -b:a 40k -movflags +faststart -n "$out"
