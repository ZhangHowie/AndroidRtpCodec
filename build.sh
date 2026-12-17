#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build
classes=$(mktemp -d build/classes.XXXXXX)
compile() {
  if command -v javac >/dev/null; then
    javac --release 8 -d "$classes" "$@"
  else
    java com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -d "$classes" "$@"
  fi
}
compile src/rtp/*.java cli/RtpTool.java
printf 'Manifest-Version: 1.0\r\nMain-Class: RtpTool\r\n\r\n' > "$classes/manifest"
mkdir "$classes/META-INF"
mv "$classes/manifest" "$classes/META-INF/MANIFEST.MF"
(cd "$classes" && zip -q -r ../tool-new.jar META-INF rtp RtpTool.class)
mv build/tool-new.jar build/rtp-tool.jar
if [[ -n ${ANDROID_JAR:-} ]]; then
  compile -cp "$classes:$ANDROID_JAR" android/rtp/*.java
  aar=$(mktemp -d build/aar.XXXXXX)
  (cd "$classes" && zip -q -r "../$(basename "$aar")/classes.jar" rtp)
  cp android/AndroidManifest.xml "$aar/"
  touch "$aar/R.txt"
  (cd "$aar" && zip -q ../android-rtp-codec.aar AndroidManifest.xml classes.jar R.txt)
  echo "Built build/android-rtp-codec.aar"
fi
