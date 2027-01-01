#!/usr/bin/env bash
# Throwaway servers for calls, all in one podman pod so that nothing takes a port on the computer: Synapse, its
# federation API over TLS (for the call service), LiveKit and lk-jwt-service. `calls-server.sh stop` removes them.
# Tests run inside the pod, see e2e/calls.sh.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
pod=${CALLS_POD:-samtal-kaios-calls}
synapse=docker.io/matrixdotorg/synapse:v1.162.0

podman pod rm -f "$pod" >/dev/null 2>&1 || true
podman volume rm -f "$pod-data" >/dev/null 2>&1 || true
[ "${1:-start}" = stop ] && exit 0

podman pod create --name "$pod" --add-host kaios.test:127.0.0.1 >/dev/null
podman run --rm -v "$pod-data:/data" -e SYNAPSE_SERVER_NAME=kaios.test -e SYNAPSE_REPORT_STATS=no "$synapse" generate >/dev/null
cat "$here/synapse.yaml" "$here/calls-synapse.yaml" |
  podman run --rm -i -v "$pod-data:/data" --entrypoint sh "$synapse" -c "cat >> /data/homeserver.yaml"
podman run -d --pod "$pod" --name "$pod-synapse" -v "$pod-data:/data" "$synapse" >/dev/null
podman run -d --pod "$pod" --name "$pod-federation" -v "$here/calls-Caddyfile:/etc/caddy/Caddyfile:ro,Z" docker.io/library/caddy:2.10 >/dev/null
podman run -d --pod "$pod" --name "$pod-livekit" -v "$here/calls-livekit.yaml:/etc/livekit.yaml:ro,Z" \
  docker.io/livekit/livekit-server:v1.13.10 --config /etc/livekit.yaml >/dev/null
podman run -d --pod "$pod" --name "$pod-jwt" \
  -e LIVEKIT_JWT_BIND=:8090 -e LIVEKIT_URL=ws://127.0.0.1:7880 \
  -e LIVEKIT_KEY=devkey -e LIVEKIT_SECRET=kaios-calls-livekit-secret-0123456789 \
  -e LIVEKIT_FULL_ACCESS_HOMESERVERS=kaios.test -e LIVEKIT_INSECURE_SKIP_VERIFY_TLS=YES_I_KNOW_WHAT_I_AM_DOING \
  ghcr.io/element-hq/lk-jwt-service:0.10.1 >/dev/null

for url in http://127.0.0.1:8008/_matrix/client/versions http://127.0.0.1:8090/healthz http://127.0.0.1:7880; do
  for attempt in $(seq 1 60); do
    podman exec "$pod-synapse" curl --fail --silent --output /dev/null "$url" && continue 2
    sleep 2
  done
  echo "No answer from $url" >&2
  podman pod logs --tail 40 "$pod" >&2
  exit 1
done
