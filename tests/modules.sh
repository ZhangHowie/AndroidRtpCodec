#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
dir=$(mktemp -d build/modules.XXXXXX)
for m in rtp-core rtp-android rtp-ffmpeg; do
  unzip -p "build/$m.aar" classes.jar > "$dir/$m.jar"
  unzip -Z1 "$dir/$m.jar" | grep '\.class$' >> "$dir/classes"
done
test -z "$(sort "$dir/classes" | uniq -d)"
for abi in arm64-v8a armeabi-v7a x86_64; do
  for name in avcodec avutil swscale rtpdecoder; do
    unzip -p build/rtp-ffmpeg.aar "jni/$abi/lib$name.so" > "$dir/test.so"
    readelf -lW "$dir/test.so" | awk '/LOAD/{if ($NF!="0x4000" && $NF!="0x10000") exit 1}'
  done
done
if command -v javac >/dev/null; then
  compiler=(javac --release 8)
else
  compiler=(java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options)
fi
"${compiler[@]}" -cp "$dir/rtp-core.jar:$dir/rtp-android.jar:$dir/rtp-ffmpeg.jar:$ANDROID_JAR" -d "$dir" examples/Playback.java tests/NativeTest.java tests/UdpTest.java
LD_LIBRARY_PATH="$PWD/build/native/host/install/lib" java -Xcheck:jni -cp "$dir:$dir/rtp-core.jar:$dir/rtp-android.jar:$dir/rtp-ffmpeg.jar:$ANDROID_JAR" NativeTest
LD_LIBRARY_PATH="$PWD/build/native/host/install/lib" java -Xcheck:jni -cp "$dir:$dir/rtp-core.jar:$dir/rtp-android.jar:$dir/rtp-ffmpeg.jar:$ANDROID_JAR" UdpTest
