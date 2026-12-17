#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
lib=$PWD/build/native/host/install/lib
classes=$(mktemp -d build/native-test.XXXXXX)
if command -v javac >/dev/null; then
  compiler=(javac --release 8)
else
  compiler=(java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options)
fi
"${compiler[@]}" -d "$classes" -cp "$ANDROID_JAR" rtp-core/rtp/*.java rtp-ffmpeg/rtp/*.java tests/NativeTest.java
LD_LIBRARY_PATH="$lib" java -Xcheck:jni -cp "$classes:$ANDROID_JAR" NativeTest
for c in H264 H265; do
  ffmpeg -y -loglevel error -i "build/input.$c" -pix_fmt yuv420p -f rawvideo "build/$c.ref"
  cmp "build/$c.ref" "build/$c.YUV420P"
done
