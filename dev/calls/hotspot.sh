#!/usr/bin/env bash
# Makes the network of phones that use this computer's hotspot as good or as bad as somewhere else. What the phones send
# and what they receive is slowed down alike, for every app and every server.
#   dev/calls/hotspot.sh <the hotspot's network interface> home|mobile|far|weak|off
# For example `nmcli device wifi hotspot` opens a hotspot, and `nmcli device` names its interface. Needs root (sudo), and
# the kernel's sch_netem and ifb.
set -euo pipefail

[ "$(id -u)" = 0 ] || exec sudo "$0" "$@"
interface=${1:?the network interface of the hotspot}
network=${2:?home, mobile, far, weak or off}
incoming=ifb-calls

tc qdisc del dev "$interface" root 2>/dev/null || true
tc qdisc del dev "$interface" ingress 2>/dev/null || true
ip link del "$incoming" 2>/dev/null || true

# Each way: half of the round trip.
case $network in
  off) exit 0 ;;
  home) each=(delay 5ms 2ms) ;;
  # A mobile network with good reception.
  mobile) each=(delay 30ms 8ms distribution normal rate 10mbit) ;;
  # A server on another continent.
  far) each=(delay 100ms 5ms distribution normal rate 20mbit) ;;
  # At the edge of the reception.
  weak) each=(delay 125ms 40ms distribution normal loss 3% rate 400kbit) ;;
  *) echo "Unknown network: $network" >&2; exit 2 ;;
esac

modprobe -a sch_netem ifb act_mirred 2>/dev/null || true
ip link add "$incoming" type ifb
ip link set "$incoming" up
tc qdisc add dev "$interface" root netem "${each[@]}"
tc qdisc add dev "$interface" ingress
tc filter add dev "$interface" parent ffff: matchall action mirred egress redirect dev "$incoming"
tc qdisc add dev "$incoming" root netem "${each[@]}"
echo "$interface is now: $network (each way: ${each[*]})."
