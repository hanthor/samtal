#!/usr/bin/env bash
# Builds Send's copy of the RTC core (README.md) for one ABI, into app/src/main/jniLibs, where it goes before the one in
# the published matrix-rtc-android AAR.
#   dev/rtc-core/build.sh arm64-v8a | armeabi-v7a | x86_64
# Needs rustup, cargo-ndk and the NDK of android.ndkVersion in ANDROID_NDK_HOME.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
abi=${1:?an ABI}
case $abi in
  arm64-v8a) target=aarch64-linux-android ;;
  armeabi-v7a) target=armv7-linux-androideabi ;;
  x86_64) target=x86_64-linux-android ;;
  *) echo "No core for $abi" >&2; exit 1 ;;
esac

source=${RTC_CORE_SOURCE:-$here/../../build/rtc-core}
"$here/source.sh" "$source"
MEDIA=1 "$source/scripts/build-android-aar.sh" --target "$target" --profile mobile-release --split-debug --skip-codegen

out=$here/../../app/src/main/jniLibs/$abi
mkdir -p "$out"
cp "$source/mobile/android/matrixrtc/src/main/jniLibs/$abi/libmatrix_rtc_ffi.so" "$out/"
"$here/check.sh" "$out/libmatrix_rtc_ffi.so"
