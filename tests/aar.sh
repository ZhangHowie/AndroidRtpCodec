#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
dir=$(mktemp -d build/consumer.XXXXXX)
unzip -q "${1:-build/android-rtp-codec.aar}" -d "$dir"
grep -q 'android:minSdkVersion="21"' "$dir/AndroidManifest.xml"
unzip -p "$dir/classes.jar" rtp/SurfaceDecoder.class > "$dir/decoder.class"
test -s "$dir/decoder.class"
if command -v javac >/dev/null; then
  javac --release 8 -cp "$dir/classes.jar" -d "$dir" tests/Test.java
else
  java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -cp "$dir/classes.jar" -d "$dir" tests/Test.java
fi
java -cp "$dir:$dir/classes.jar" Test
