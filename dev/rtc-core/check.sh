#!/usr/bin/env bash
# Fails unless every given libmatrix_rtc_ffi.so, or APK, has Send's copy of the RTC core for all its ABIs. Without it
# calls work, but connect only after Answer (MediaAhead.kt), so nothing else would tell.
#   dev/rtc-core/check.sh <libmatrix_rtc_ffi.so or .apk> ...
set -euo pipefail

symbol=Java_dev_send_matrix_calls_MediaAheadCore_connect
failed=0
check() {
  if [ "$(grep -c "$symbol")" -gt 0 ]; then echo "$1: Send's copy of the RTC core"; else echo "::error::$1 has the published RTC core, not Send's (dev/rtc-core)"; failed=1; fi
}
for file in "$@"; do
  case $file in
    *.apk)
      libraries=$(unzip -Z1 "$file" 'lib/*/libmatrix_rtc_ffi.so')
      for library in $libraries; do check "$file $library" < <(unzip -p "$file" "$library"); done ;;
    *) check "$file" < "$file" ;;
  esac
done
exit $failed
