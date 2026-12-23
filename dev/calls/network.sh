#!/usr/bin/env bash
# Puts a distance between the test backend and the ones who use it, the emulator and the browser: each request and answer,
# and each packet of sound, takes half of the round trip longer. The backend's own services stay next to each other, as
# they are in a data centre. Without it the emulator's homeserver answers at once, which no real one does.
#   dev/calls/network.sh 80      a round trip of 80 ms
#   dev/calls/network.sh off
# Needs root and the kernel's sch_netem; changes the loopback interface for the backend's ports only.
set -euo pipefail

[ "$(id -u)" = 0 ] || exec sudo "$0" "$@"
round_trip=${1:?a round trip in milliseconds, or off}
mark=0x5e
# The emulator and the browser are this user's; the backend's containers are others'.
user=${SUDO_UID:?run it as the user the emulator belongs to}
# Synapse, lk-jwt-service and LiveKit (dev/matrix/compose.yaml), and LiveKit's media.
rules=(
  "-p tcp -m multiport --ports 8008,8090,7880,7881"
  "-p udp -m multiport --ports 50100:50200"
)

tc qdisc del dev lo root 2>/dev/null || true
for rule in "${rules[@]}"; do
  # shellcheck disable=SC2086
  while iptables -t mangle -D OUTPUT -o lo $rule -m owner --uid-owner "$user" -j CONNMARK --set-mark "$mark" 2>/dev/null; do :; done
  # shellcheck disable=SC2086
  while iptables -t mangle -D OUTPUT -o lo $rule -m connmark --mark "$mark" -j MARK --set-mark "$mark" 2>/dev/null; do :; done
done
[ "$round_trip" = off ] && exit 0

if ! modprobe sch_netem 2>/dev/null; then
  # GitHub's runners leave it out of the kernel package they install.
  apt-get install -y -qq "linux-modules-extra-$(uname -r)" >/dev/null
  modprobe sch_netem
fi
for rule in "${rules[@]}"; do
  # shellcheck disable=SC2086
  iptables -t mangle -A OUTPUT -o lo $rule -m owner --uid-owner "$user" -j CONNMARK --set-mark "$mark"
  # Their connections in both directions: the answers are the backend's.
  # shellcheck disable=SC2086
  iptables -t mangle -A OUTPUT -o lo $rule -m connmark --mark "$mark" -j MARK --set-mark "$mark"
done
# Everything goes the usual way (band 1) but what is marked. Loopback carries both directions, so each packet waits once.
tc qdisc add dev lo root handle 1: prio bands 4 priomap 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0
tc qdisc add dev lo parent 1:4 handle 40: netem delay "$(awk "BEGIN { print $round_trip / 2 }")ms" limit 20000
tc filter add dev lo parent 1: protocol ip handle "$mark" fw flowid 1:4
echo "A round trip to the backend takes ${round_trip} ms more: $(curl --noproxy '*' -s -o /dev/null -w 'connecting %{time_connect} s, answered after %{time_total} s' http://127.0.0.1:8008/_matrix/client/versions)."
