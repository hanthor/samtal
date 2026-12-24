#!/usr/bin/env bash
# Builds the Matrix Rust SDK for the browser into web/core/dist, where the web app picks it up (web/README.md).
# Needs Rust with the wasm32-unknown-unknown target, and wasm-bindgen of the version in Cargo.lock. With wasm-opt
# (Binaryen) the result is smaller; without it, it works the same.
set -euo pipefail
cd "$(dirname "$0")"

wanted=$(sed -n '/^name = "wasm-bindgen"$/{n;s/version = "\(.*\)"/\1/p}' Cargo.lock)
found=$(wasm-bindgen --version 2>/dev/null | cut -d' ' -f2 || true)
if [ "$found" != "$wanted" ]; then
    echo "wasm-bindgen $wanted is needed (found: ${found:-none}): cargo install wasm-bindgen-cli --version $wanted --locked" >&2
    exit 1
fi

cargo build --release --locked --target wasm32-unknown-unknown
built=${CARGO_TARGET_DIR:-target}/wasm32-unknown-unknown/release/samtal_core.wasm
wasm-bindgen --target web --no-typescript --out-dir dist "$built"

if command -v wasm-opt > /dev/null; then
    # Only what browsers have: with --all-features the file is one that Chromium refuses to load.
    wasm-opt -Os --enable-bulk-memory --enable-nontrapping-float-to-int --enable-sign-ext --enable-mutable-globals \
        --enable-reference-types --enable-multivalue dist/samtal_core_bg.wasm -o dist/small.wasm
    mv dist/small.wasm dist/samtal_core_bg.wasm
else
    echo "wasm-opt isn't installed: the core stays about a megabyte larger."
fi
ls -l dist
