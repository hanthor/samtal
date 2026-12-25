#!/usr/bin/env bash
# Tests what Send changes in the RTC core, against a LiveKit server in Docker.
#   dev/rtc-core/test.sh <directory for the sources>
# Needs Docker, rustup and a clang that libwebrtc's headers accept (the sources' own script gets it on Ubuntu).
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
source=${1:?a directory for the sources}
"$here/source.sh" "$source"
# What libwebrtc links to on Linux.
if ! pkg-config --exists glib-2.0; then sudo apt-get install -y -qq libglib2.0-dev >/dev/null; fi
if ! command -v clang++-21 >/dev/null; then "$source/scripts/install-clang.sh"; fi
export CC=clang-21 CXX=clang++-21

secret=send-rtc-core-test-0123456789abcdef
server=$(docker run -d --rm --network host -e LIVEKIT_CONFIG="{port: 7880, bind_addresses: [127.0.0.1], rtc: {tcp_port: 7881, udp_port: 7882, node_ip: 127.0.0.1, enable_loopback_candidate: true}, keys: {test: $secret}}" livekit/livekit-server:v1.13.10)
trap 'docker logs --tail 60 "$server"; docker stop "$server" >/dev/null' EXIT

token() {
  python3 - "$1" "$2" "$secret" <<'P'
import base64, hashlib, hmac, json, sys, time
part = lambda data: base64.urlsafe_b64encode(data).rstrip(b"=")
claims = {"iss": "test", "sub": sys.argv[1], "exp": int(time.time()) + 3600, "video": {"roomJoin": True, "room": sys.argv[2]}}
body = part(b'{"alg":"HS256","typ":"JWT"}') + b"." + part(json.dumps(claims).encode())
print((body + b"." + part(hmac.new(sys.argv[3].encode(), body, hashlib.sha256).digest())).decode())
P
}
# The tests that need the server share its two people, so each has a room to itself.
live() {
  LIVEKIT_TEST_URL=ws://127.0.0.1:7880 LIVEKIT_TEST_ALICE=$(token alice "$1") LIVEKIT_TEST_BOB=$(token bob "$1") \
    cargo test -p matrix-rtc-livekit "$1" -- --ignored --nocapture | tee "$source/$1.log"
  # A name that matches nothing passes too.
  grep -q "$1 ... ok\|test result: ok. 1 passed" "$source/$1.log"
}

cd "$source"
cargo test -p matrix-rtc-core -p matrix-rtc-livekit
live a_call_takes_the_connection_made_while_it_rang
live a_wanted_track_is_received_again_after_a_full_reconnect
live a_call_is_closed_while_our_sound_is_being_published
