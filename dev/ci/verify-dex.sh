#!/usr/bin/env bash
# Runs ART's verifier over an APK on the connected device or emulator, without installing it, and fails on any
# method it rejects. R8 can emit such code, and the app then dies with VerifyError when the class loads. The
# `minified` test build can't show it: its keep rules change what R8 does to Send's own classes.
set -euo pipefail

apk=${1:?usage: verify-dex.sh APK}
dir=/data/local/tmp/verify-dex
abi=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
case $abi in
  arm64-v8a) isa=arm64 ;;
  x86_64) isa=x86_64 ;;
  *) echo "verify-dex: unsupported ABI $abi" >&2; exit 2 ;;
esac

adb shell "rm -rf $dir && mkdir -p $dir"
adb push "$apk" "$dir/app.apk" >/dev/null
since=$(adb shell 'date "+%m-%d %H:%M:%S.000"' | tr -d '\r')
adb shell "/apex/com.android.art/bin/dex2oat64 --dex-file=$dir/app.apk --oat-file=$dir/app.odex \
  --instruction-set=$isa --compiler-filter=verify"
log=$(adb logcat -d -b main,system -T "$since" | grep dex2oat || true)
adb shell "rm -rf $dir"

# dex2oat exits 0 for a rejected method, so the log is the result. No log at all means nothing was checked.
if [ -z "$log" ]; then echo "verify-dex: dex2oat logged nothing; cannot tell" >&2; exit 2; fi
if grep -E 'Verification error|Verifier rejected|failed to verify' <<<"$log" | cut -c1-400; then
  echo "verify-dex: ART rejects code in $apk" >&2
  exit 1
fi
echo "verify-dex: $apk verifies"
