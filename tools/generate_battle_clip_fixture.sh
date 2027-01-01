#!/usr/bin/env bash
# Local instrumentation input only; the generated binary is never published.
set -euo pipefail
cd "$(dirname "$0")/.."
out=app/src/androidTest/assets/battle-clip-synthetic.mp4
mkdir -p "$(dirname "$out")"
ffmpeg -v error \
  -f lavfi -i 'color=c=0x262626:size=360x800:rate=10:duration=4' \
  -f lavfi -i 'sine=frequency=600:sample_rate=48000:duration=4' \
  -vf 'drawbox=x=31:y=402:w=98:h=8:c=0x626262:t=fill,drawbox=x=31:y=404:w=78:h=4:c=0x30CB81:t=fill,drawbox=x=242:y=243:w=98:h=8:c=0x626262:t=fill,drawbox=x=242:y=245:w=50:h=4:c=0x30CB81:t=fill' \
  -c:v libx264 -threads 1 -preset ultrafast -g 10 -keyint_min 10 -bf 0 -pix_fmt yuv420p \
  -c:a aac -b:a 40k -movflags +faststart -n "$out"
