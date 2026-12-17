#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
dir=$(mktemp -d build/auto.XXXXXX)
for m in rtp-core rtp-android; do
  unzip -p "build/$m.aar" classes.jar > "$dir/$m.jar"
done
cp="$dir/rtp-core.jar:$dir/rtp-android.jar:$ANDROID_JAR"
if command -v javac >/dev/null; then
  javac --release 8 -cp "$cp" -d "$dir" tests/AutoTest.java
else
  java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -cp "$cp" -d "$dir" tests/AutoTest.java
fi
java -cp "$dir:$cp" AutoTest
