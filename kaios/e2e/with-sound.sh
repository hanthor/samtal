#!/bin/sh
# Playwright's image has no sound server, and without one an AudioContext never starts. A silent one will do.
set -e
apt-get update -qq >/dev/null
apt-get install -y -qq pulseaudio >/dev/null 2>&1
pulseaudio -D --system --exit-idle-time=-1 -n -L module-null-sink \
  -L "module-native-protocol-unix auth-anonymous=1 socket=/tmp/pulse.sock" 2>/dev/null
export PULSE_SERVER=unix:/tmp/pulse.sock
exec "$@"
