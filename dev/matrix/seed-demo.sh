#!/usr/bin/env bash
set -euo pipefail

compose=(docker compose -f dev/matrix/compose.yaml)
password='local-dev-password'
base='http://127.0.0.1:8008'

append_once() {
  local marker=$1
  # </dev/null: `exec -T` forwards stdin, which holds the block to append.
  if "${compose[@]}" exec -T synapse grep -q "^# $marker" /data/homeserver.yaml </dev/null; then return 1; fi
  { printf '# %s\n' "$marker"; cat; } | "${compose[@]}" exec -T synapse sh -c 'cat >> /data/homeserver.yaml'
}

changed=
# The emulator tests sign in several SDK clients (Alice's devices, Bob) within seconds, which
# Synapse's default login rate limit (burst of 5 per address) rejects. Relax it on this
# disposable server only.
append_once send-test-overrides <<'YAML' && changed=1
rc_login:
  address: {per_second: 10, burst_count: 100}
  account: {per_second: 10, burst_count: 100}
  failed_attempts: {per_second: 10, burst_count: 100}
YAML
# The tests make more rooms in a few minutes than Synapse lets one person make (burst of 10).
append_once send-room-overrides <<'YAML' && changed=1
rc_room_creation: {per_second: 10, burst_count: 100}
YAML
# MatrixRTC (Element Call): MSC4143 transport discovery naming lk-jwt-service from compose.yaml,
# MSC4140 delayed events for the call's delayed leave, and room-event rate limits that leave room for
# call memberships, rings and their key exchange next to the tests' messages.
append_once send-matrixrtc-overrides <<'YAML' && changed=1
experimental_features:
  msc4143_enabled: true
matrix_rtc:
  transports:
    - type: livekit
      livekit_service_url: http://10.0.2.2:8090
max_event_delay_duration: 24h
rc_message: {per_second: 50, burst_count: 200}
rc_delayed_event_mgmt: {per_second: 10, burst_count: 100}
YAML
# Signing in through the browser (ZZZZBrowserSignInIntegrationTest): Synapse offers SSO once it has some provider, whose
# address is never opened here, and gives a signed-in user a token like the one the browser would bring back.
append_once send-browser-sign-in-overrides <<'YAML' && changed=1
cas_config: {enabled: true, server_url: "http://127.0.0.1:9"}
login_via_existing_session: {enabled: true, require_ui_auth: false, token_timeout: 5m}
YAML
if [ -n "$changed" ]; then
  "${compose[@]}" restart synapse
  ready=
  for attempt in $(seq 1 60); do
    if curl --fail --silent "$base/_matrix/client/versions" >/dev/null; then
      ready=1
      break
    fi
    sleep 2
  done
  if [ -z "$ready" ]; then "${compose[@]}" logs synapse; exit 1; fi
fi

# Carol only ever gets invited (conversation details → Add people).
# Dana and Erin are only ZZZZIdentityResetIntegrationTest's: resetting identities there leaves Alice's and Bob's as they were.
# Frank calls from a browser, and Grace is whom he tries that with first (start-caller.sh).
# The last two stand in for a WhatsApp bridge and someone on the other side of it (ZZReadingAndBridgesIntegrationTest).
for user in alice bob carol dana erin frank grace whatsappbot whatsapp_maya; do
  "${compose[@]}" exec -T synapse register_new_matrix_user -c /data/homeserver.yaml \
    -u "$user" -p "$password" --no-admin http://localhost:8008
done

alice_json=$(curl --fail --silent --show-error -H 'Content-Type: application/json' \
  -d "{\"type\":\"m.login.password\",\"user\":\"alice\",\"password\":\"$password\"}" \
  "$base/_matrix/client/v3/login")
alice_token=$(jq -r '.access_token' <<<"$alice_json")
curl --fail --silent --show-error -X POST -H "Authorization: Bearer $alice_token" \
  -H 'Content-Type: application/json' \
  -d '{"name":"Unencrypted test fixture","preset":"private_chat"}' \
  "$base/_matrix/client/v3/createRoom" >/dev/null

bob_json=$(curl --fail --silent --show-error -H 'Content-Type: application/json' \
  -d "{\"type\":\"m.login.password\",\"user\":\"bob\",\"password\":\"$password\"}" \
  "$base/_matrix/client/v3/login")
bob_token=$(jq -r '.access_token' <<<"$bob_json")
bob_id=$(jq -r '.user_id' <<<"$bob_json")
curl --fail --silent --show-error -X PUT -H "Authorization: Bearer $bob_token" \
  -H 'Content-Type: application/json' -d '{"displayname":"Bob"}' \
  "$base/_matrix/client/v3/profile/$bob_id/displayname" >/dev/null

printf 'Seeded Alice and Bob, Bob display name, and an unencrypted fixture room; Send creates the encrypted demo room.\n'
