#!/usr/bin/env bash
# The call test as an app of its own, to install without Samtal: `./calltest-zip.sh [out.zip]` after `npm run build`.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=$(realpath -m "${1:-$here/calltest.zip}")
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
cp -r "$here/dist/calltest" "$here/dist/call-worklet.js" "$here/dist/icon-56.png" "$here/dist/icon-112.png" "$stage/"
mv "$stage/calltest/manifest.webmanifest" "$stage/manifest.webmanifest"
rm -f "$out"
(cd "$stage" && zip -qr "$out" .)
echo "$out"
