#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build
if command -v javac >/dev/null; then
  javac --release 8 -d build rtp-core/rtp/*.java tests/Test.java tests/TsBufferTest.java
else
  java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -d build rtp-core/rtp/*.java tests/Test.java tests/TsBufferTest.java
fi
java -cp build TsBufferTest
for codec in H264 H265; do
  options=(-c:v libx264 -f h264)
  if [[ $codec == H265 ]]; then
    options=(-c:v libx265 -x265-params pools=none:log-level=error -f hevc)
  fi
  ffmpeg -v error -y -f lavfi -i testsrc2=size=320x240 -frames:v 1 "${options[@]}" "build/input.$codec"
done
python3 - <<'PY'
from PIL import Image
for sampling in (1,2):
    Image.effect_noise((320,240),45).convert("RGB").save("build/input"+str(sampling),"JPEG",subsampling=sampling)
PY
for sampling in 1 2; do
  cp "build/input$sampling" build/input.MJPEG
  java -cp build Test
  for codec in H264 H265 MJPEG; do
    for name in input output; do
      ffmpeg -y -v error -i "build/$name.$codec" -f rawvideo "build/$name.raw"
    done
    test -s build/input.raw
    cmp build/input.raw build/output.raw
  done
done
echo "All decoded pixels match"
