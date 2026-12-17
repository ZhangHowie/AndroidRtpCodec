#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
abi=$1
out=$root/build/native/$abi
mkdir -p "$out"
cd "$out"
if [[ ! -f ffmpeg-7.1.3/configure ]]; then
  if [[ -n ${FFMPEG_ARCHIVE:-} ]]; then
    cp "$FFMPEG_ARCHIVE" ffmpeg.tar.xz
  else
    curl -fLsS --retry 3 https://ffmpeg.org/releases/ffmpeg-7.1.3.tar.xz -o ffmpeg.tar.xz
  fi
  echo 'f0bf043299db9e3caacb435a712fc541fbb07df613c4b893e8b77e67baf3adbe  ffmpeg.tar.xz' | sha256sum -c -
  tar xf ffmpeg.tar.xz
fi
cd ffmpeg-7.1.3
case $abi in
  arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
  armeabi-v7a) arch=arm; target=armv7a-linux-androideabi ;;
  x86_64) arch=x86_64; target=x86_64-linux-android ;;
  host) ;;
  *) exit 2 ;;
esac
if [[ $abi == host ]]; then
  opts=(--disable-x86asm)
  cc=gcc
  jni=(-I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux")
else
  tools=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin
  cc=$tools/${target}21-clang
  opts=(--enable-cross-compile --arch="$arch" --target-os=android --cc="$cc"
    --ar="$tools/llvm-ar" --nm="$tools/llvm-nm" --ranlib="$tools/llvm-ranlib"
    --strip="$tools/llvm-strip" --disable-x86asm --extra-ldflags=-Wl,-z,max-page-size=16384)
  jni=(-Wl,-z,max-page-size=16384 -landroid)
fi
if [[ ! -f ffbuild/config.mak ]]; then
  ./configure "${opts[@]}" --prefix="$out/install" --enable-shared --disable-static --enable-pic \
    --disable-debug --disable-doc --disable-programs --disable-network --disable-autodetect \
    --disable-avformat --disable-avdevice --disable-avfilter --disable-swresample \
    --disable-everything --enable-decoder=h264,hevc,mjpeg --enable-swscale
fi
make -j"${JOBS:-3}" install > "$out/build.log"
lib=$out/install/lib
"$cc" -shared -fPIC -O2 -Wl,--no-undefined -I"$out/install/include" "$root/rtp-ffmpeg/decoder.c" \
  -L"$lib" -lavcodec -lavutil -lswscale "${jni[@]}" -o "$lib/librtpdecoder.so"
