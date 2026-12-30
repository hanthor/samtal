#!/usr/bin/env bash
# A throwaway homeserver on 127.0.0.1:8008: `server.sh synapse` (the version that Samtal's Android tests use) or
# `server.sh spindle` (https://github.com/tuna-os/spindle). `server.sh stop` removes it.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
synapse=matrixdotorg/synapse:v1.162.0
spindle=ghcr.io/tuna-os/spindle:v0.1.12
name=samtal-kaios-server
# SERVER_PORT moves it, with HOMESERVER telling the test where.
port=${SERVER_PORT:-8008}

docker rm -f "$name" >/dev/null 2>&1 || true
docker volume rm "$name" >/dev/null 2>&1 || true

case "${1:-synapse}" in
  stop) exit 0 ;;
  synapse)
    docker run --rm -v "$name:/data" -e SYNAPSE_SERVER_NAME=kaios.test -e SYNAPSE_REPORT_STATS=no "$synapse" generate
    docker run --rm -i -v "$name:/data" --entrypoint sh "$synapse" -c 'cat >> /data/homeserver.yaml' < "$here/synapse.yaml"
    docker run -d --name "$name" -p "127.0.0.1:$port:8008" -v "$name:/data" "$synapse" >/dev/null
    ;;
  spindle)
    # Spindle names the address it is reached at to clients, so it has to be the real one.
    config=$(mktemp)
    sed "s|__PORT__|$port|" "$here/spindle.toml" >"$config"
    chmod 644 "$config"
    docker run -d --name "$name" -p "127.0.0.1:$port:8008" \
      -v "$config:/etc/spindle/spindle.toml:ro" "$spindle" >/dev/null
    ;;
  *)
    echo "usage: server.sh [synapse|spindle|stop]" >&2
    exit 2
    ;;
esac

for _ in $(seq 1 60); do
  curl --fail --silent "http://127.0.0.1:$port/_matrix/client/versions" >/dev/null && exit 0
  sleep 2
done
docker logs "$name"
exit 1
