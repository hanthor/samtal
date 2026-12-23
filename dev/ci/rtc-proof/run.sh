#!/usr/bin/env bash
# The calls with Element once, then the network-loss test four times more; each run's outcome goes to $1.
set -u
out=$1; mkdir -p "$out"; failed=0
class=dev.send.matrix.ZZCallsWithElementIntegrationTest
for run in "1 $class" "2 $class#aCallSurvivesLosingTheNetwork" "3 $class#aCallSurvivesLosingTheNetwork" "4 $class#aCallSurvivesLosingTheNetwork" "5 $class#aCallSurvivesLosingTheNetwork"; do
  n=${run%% *}
  dev/ci/gradle-log.sh "$out/gradle-$n.log" --no-daemon "-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g" :app:connectedDebugAndroidTest --rerun "-Pandroid.testInstrumentationRunnerArguments.class=${run#* }" || failed=1
  cp -r app/build/outputs/androidTest-results/connected/debug "$out/results-$n"
done
python3 - "$out" <<'P' | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
import glob, sys, xml.etree.ElementTree as ET
for f in sorted(glob.glob(sys.argv[1] + "/results-*/**/*.xml", recursive=True)):
    for t in ET.parse(f).getroot().iter("testcase"):
        bad = t.find("failure")
        print("PROOF", f.split("results-")[1][0], t.get("name"), "FAILED: " + (bad.get("message") or bad.text or "").split("\n")[0][:300] if bad is not None else "passed", t.get("time"))
P
exit $failed
