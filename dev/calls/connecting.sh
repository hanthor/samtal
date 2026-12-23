#!/usr/bin/env bash
# How the first two calls in a log of dev/calls/speed.sh, or of `adb logcat -v epoch`, got their connections: Send's steps
# and what Element Call's core did in between (matrix-rtc), without the texts of the offers.
#   dev/calls/connecting.sh <log>
set -euo pipefail
awk '
  /SendCallTiming/ && / asked for$/ { calls++ }
  calls >= 1 && calls <= 2 && (/SendCallTiming/ || /matrix-rtc/) { print substr($0, 1, 260) }
' "${1:?a log}" | grep -vE 'stats|audio level|speaker|Ping|Pong' | head -n "${LINES_SHOWN:-260}"
