#!/usr/bin/env bash
# A throwaway Synapse on 127.0.0.1:8008, running the version that Samtal's Android tests use. `synapse.sh stop` removes it.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
image=matrixdotorg/synapse:v1.162.0
name=samtal-kaios-synapse
# SYNAPSE_PORT moves it, with HOMESERVER telling the test where.
port=${SYNAPSE_PORT:-8008}

docker rm -f "$name" >/dev/null 2>&1 || true
docker volume rm "$name" >/dev/null 2>&1 || true
[ "${1:-}" = stop ] && exit 0

docker run --rm -v "$name:/data" -e SYNAPSE_SERVER_NAME=kaios.test -e SYNAPSE_REPORT_STATS=no "$image" generate
docker run --rm -i -v "$name:/data" --entrypoint sh "$image" -c 'cat >> /data/homeserver.yaml' < "$here/homeserver.yaml"
docker run -d --name "$name" -p 127.0.0.1:$port:8008 -v "$name:/data" "$image" >/dev/null
for _ in $(seq 1 60); do
  curl --fail --silent "http://127.0.0.1:$port/_matrix/client/versions" >/dev/null && exit 0
  sleep 2
done
docker logs "$name"
exit 1
