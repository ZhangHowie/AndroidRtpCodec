#!/usr/bin/env bash
# 只下载编译用的接口，运行时通过 Maven 传递依赖解析 Media3。
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p build/m3
cd build/m3
for name in common datasource decoder extractor exoplayer; do
  curl -fsSL "https://dl.google.com/dl/android/maven2/androidx/media3/media3-$name/1.5.1/media3-$name-1.5.1.aar" -o "$name.aar"
  unzip -p "$name.aar" classes.jar > "$name.jar"
done
curl -fsSL https://repo.maven.apache.org/maven2/com/google/guava/guava/33.3.1-android/guava-33.3.1-android.jar -o guava.jar
