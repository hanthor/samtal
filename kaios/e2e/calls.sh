#!/usr/bin/env bash
# The call tests: servers in a pod (calls-server.sh), then e2e/calls.mjs in Playwright's Firefox 123 inside it.
# `npm run build` first. PEER=<matrix-rust-rtc checkout with web/pkg/browser built and web/demo installed> adds the
# calls with the core that Samtal for Android runs. KEEP=1 leaves the servers up.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
export CALLS_POD=${CALLS_POD:-samtal-kaios-calls}

"$here/calls-server.sh"
[ -n "${KEEP:-}" ] || trap '"$here/calls-server.sh" stop' EXIT
args=(--rm --pod "$CALLS_POD" --security-opt label=disable -v "$here/..:/app" -w /app -e ONLY_PEER="${ONLY_PEER:-}" -e DEBUG_CALLS="${DEBUG_CALLS:-}")
[ -z "${PEER:-}" ] || args+=(-v "$PEER:/peer" -e PEER_DIR=/peer/web/demo)
podman run "${args[@]}" mcr.microsoft.com/playwright:v1.42.1-jammy e2e/with-sound.sh sh -c 'npx -y node@22 e2e/calltest.mjs && npx -y node@22 e2e/calls.mjs'
