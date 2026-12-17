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
compile rtp-core/rtp/*.java cli/RtpTool.java
printf 'Manifest-Version: 1.0\r\nMain-Class: RtpTool\r\n\r\n' > "$classes/manifest"
mkdir "$classes/META-INF"
mv "$classes/manifest" "$classes/META-INF/MANIFEST.MF"
(cd "$classes" && zip -q -r tool.jar META-INF rtp RtpTool.class)
mv "$classes/tool.jar" build/rtp-tool.jar
core=$classes
for module in rtp-core rtp-android rtp-ffmpeg rtp-miracast; do
  if [[ $module != rtp-core ]]; then
    [[ -n ${ANDROID_JAR:-} ]] || continue
    if [[ $module == rtp-ffmpeg && ${WITH_FFMPEG:-0} != 1 ]]; then continue; fi
    classes=$(mktemp -d build/classes.XXXXXX)
    deps="$core:$ANDROID_JAR"
    if [[ $module == rtp-miracast ]]; then
      [[ ${WITH_MIRACAST:-0} == 1 ]] || continue
      for jar in common datasource decoder extractor exoplayer guava; do deps="$deps:build/m3/$jar.jar"; done
    fi
    compile -cp "$deps" "$module"/rtp/*.java
  fi
  aar=$(mktemp -d build/aar.XXXXXX)
  (cd "$classes" && zip -q -r classes.jar rtp)
  mv "$classes/classes.jar" "$aar/"
  sed "s/androidrtpcodec/${module//-/}/" rtp-android/AndroidManifest.xml > "$aar/AndroidManifest.xml"
  touch "$aar/R.txt"
  if [[ $module == rtp-ffmpeg ]]; then
    cp rtp-ffmpeg/proguard.txt "$aar/"
    mkdir -p "$aar/assets/rtp-ffmpeg"
    cp rtp-ffmpeg/{COPYING.LGPLv2.1,NOTICE} "$aar/assets/rtp-ffmpeg/"
    for abi in arm64-v8a armeabi-v7a x86_64; do
      mkdir -p "$aar/jni/$abi"
      cp build/native/"$abi"/install/lib/lib{avcodec,avutil,swscale,rtpdecoder}.so "$aar/jni/$abi/"
    done
  fi
  (cd "$aar" && zip -q -r "$module.aar" .)
  mv "$aar/$module.aar" build/
done
