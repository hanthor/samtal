#!/usr/bin/env bash
# Checks out the release of matrix-rust-rtc that Send uses and applies Send's patches to it.
#   dev/rtc-core/source.sh <directory>
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
# v0.6.1, the version of matrix-rtc-android that Element Call Android asks for: its Kotlin classes go with this core.
commit=b14ae2b8b63a4135306838bf9c8ee7da0bd642e3
source=${1:?a directory for the sources}

mkdir -p "$source"
git -C "$source" init -q
git -C "$source" fetch -q --depth 1 https://github.com/element-hq/matrix-rust-rtc "$commit"
git -C "$source" checkout -q --force "$commit"
git -C "$source" clean -qfd crates
for patch in "$here"/patches/*.patch; do git -C "$source" apply --verbose "$patch"; done
