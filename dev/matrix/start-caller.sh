#!/usr/bin/env bash
# Starts the other side of the test calls, Frank with Element Call in headless Chrome on http://127.0.0.1:8092 (caller/caller.mjs),
# and checks the backend with a call between two of them first. Run after seed-demo.sh and check-rtc.sh. Needs Node and
# Chrome; CHROME names another Chromium. Its log and process ID go to $1 (default: a new temporary directory).
set -euo pipefail

cd "$(dirname "$0")/caller"
logs=${1:-$(mktemp -d)}
mkdir -p "$logs"
npm ci --no-audit --no-fund --silent

CALLER=grace PORT=8093 node caller.mjs > "$logs/second-caller.log" 2>&1 &
second=$!
trap 'kill "$second" 2>/dev/null || true' EXIT
nohup node caller.mjs > "$logs/caller.log" 2>&1 < /dev/null &
echo $! > "$logs/caller.pid"

for port in 8092 8093; do
  for attempt in $(seq 1 30); do
    curl --noproxy '*' --fail --silent "http://127.0.0.1:$port/state" >/dev/null && break
    [ "$attempt" = 30 ] && { cat "$logs"/*.log >&2; exit 1; }
    sleep 1
  done
done
node check.mjs || { cat "$logs"/*.log >&2; exit 1; }
echo "The caller goes on running (process $(cat "$logs/caller.pid"), $logs/caller.log)."
