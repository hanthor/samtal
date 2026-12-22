#!/usr/bin/env bash
# Waits for a GitHub Actions run and, when it fails, runs its failed jobs once more: an emulator that hiccups must not
# cost a release, and a second failure is a real one.
#
#   dev/release/follow-run.sh <run id>
#
# Needs GH_TOKEN with actions: write, and GH_REPO or a checkout. Exits 0 when the run succeeded in the end.
set -euo pipefail
run="$1"
# Watching ends early when GitHub hiccups, so the verdict is always read from the run itself.
finish() {
  for _ in $(seq 1 "${FOLLOW_TRIES:-240}"); do
    state="$(gh run view "$run" --json status,conclusion,attempt --jq '[.status, .conclusion, .attempt] | join(" ")' || true)"
    read -r status conclusion attempt <<< "$state" || true
    if [ "$status" = completed ] && [ "$attempt" -ge "$1" ]; then return; fi
    sleep "${FOLLOW_SECONDS:-30}"
  done
  echo "::error::Run $run didn't finish in time."
  exit 1
}

finish 1
if [ "$conclusion" = failure ] && [ "$attempt" = 1 ]; then
  echo "::warning::Run $run failed; running its failed jobs once more."
  gh run rerun "$run" --failed
  finish 2
fi
echo "Run $run: $conclusion (attempt $attempt)."
[ "$conclusion" = success ]
