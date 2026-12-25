#!/usr/bin/env bash
# Measures calls (ZZCallSpeedTest) on the connected emulator, against dev/matrix's backend and its browser caller, over
# networks of several delays, for one build or for several to compare. The builds take turns, so that a slow minute of
# the machine doesn't count against one of them.
#   dev/calls/speed.sh <results directory> <name>=<directory with the app's and its test's APK> ...
# ROUNDS (per run), TURNS and DELAYS (round trips in ms) change how much is measured. speed.py sums the results up.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
results=${1:?a directory for the results}
shift
mkdir -p "$results"
# Element Call's core tells how it connects to the media server.
adb shell setprop log.tag.SendCallTiming DEBUG
read -ra delays <<<"${DELAYS:-40 120}"
trap '"$here/network.sh" off' EXIT

for turn in $(seq 1 "${TURNS:-2}"); do
  for build in "$@"; do
    name=${build%%=*}
    # dev.send.matrix is what builds before the app ID changed go by.
    for app in io.github.hanthor.samtal dev.send.matrix; do
      adb uninstall "$app" >/dev/null 2>&1 || true
      adb uninstall "$app.test" >/dev/null 2>&1 || true
    done
    for apk in "${build#*=}"/*.apk; do adb install -g -t "$apk" >/dev/null; done
    app=$(adb shell pm list packages | tr -d '\r' | sed -nE 's/^package:(io\.github\.hanthor\.samtal|dev\.send\.matrix)$/\1/p')
    for delay in "${delays[@]}"; do
      "$here/network.sh" "$delay"
      # Each in a process of its own: its first round is the first call since Send was started.
      for test in calling answering ringingBySync ringingByPush; do
        adb logcat -c
        echo "::group::$name, $delay ms, turn $turn: $test"
        adb shell am instrument -w -e callSpeedRounds "${ROUNDS:-4}" -e class "dev.send.matrix.ZZCallSpeedTest#$test" \
          "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee "$results/$name-$delay-$turn-$test.txt"
        echo '::endgroup::'
        adb logcat -d -v epoch > "$results/$name-$delay-$turn-$test.log"
        # The same calls as phones.py sees them from outside.
        "$here/phones.py" events > "$results/$name-$delay-$turn-$test.events" || true
        case $turn-$test in 1-calling | 1-answering)
          # The first call, for a look at what lies between two steps without downloading the results.
          echo "::group::$name, $delay ms: how $test connected"
          "$here/connecting.sh" "$results/$name-$delay-$turn-$test.log" || true
          echo '::endgroup::' ;;
        esac
        grep -q '^OK' "$results/$name-$delay-$turn-$test.txt" || echo "::warning::$name, $delay ms, $test didn't finish"
      done
    done
  done
done
