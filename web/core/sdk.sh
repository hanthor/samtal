#!/usr/bin/env bash
# Puts the Matrix SDK that Cargo.toml asks for into web/core/sdk: the published one with many-chats.patch.
#
# The SDK's task that works out the last message of each conversation stops for good once more conversations change at
# one time than its queue holds (500), as at the first sign-in of an account with many: tokio's "you missed some" is
# taken for "closed". Up to 0.21.0 and on its main branch in December 2026. The patch can go once a release has a fix.
# It also has the newest conversations stored first: a browser takes about a minute for 700 of them.
set -euo pipefail
cd "$(dirname "$0")"

version=0.21.0
sha256=48b2589a660de0aa75c36938000b19f598491ffe29ed42c7de90855f06691c81

stamp="$version $(sha256sum many-chats.patch | cut -d' ' -f1)"
[ "$(cat sdk/.stamp 2>/dev/null)" = "$stamp" ] && exit 0
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
curl -fsSL -o "$work/crate" "https://static.crates.io/crates/matrix-sdk/matrix-sdk-$version.crate"
echo "$sha256  $work/crate" | sha256sum --check --quiet
tar -xzf "$work/crate" -C "$work"
patch -s -p1 -d "$work/matrix-sdk-$version" < many-chats.patch
echo "$stamp" > "$work/matrix-sdk-$version/.stamp"
rm -rf sdk
mv "$work/matrix-sdk-$version" sdk
