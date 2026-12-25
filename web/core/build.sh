#!/usr/bin/env bash
# Builds the Matrix Rust SDK for the browser into web/core/dist, where the web app picks it up (web/README.md), and
# beside it what calls need: Element's call engine, the one the phone app has, and LiveKit's client.
# Needs git, curl, Python, Rust with the wasm32-unknown-unknown target, and wasm-bindgen of the version in Cargo.lock. With wasm-opt
# (Binaryen) the result is smaller; without it, it works the same.
set -euo pipefail
cd "$(dirname "$0")"

engine_commit=8f3206ced4aa6a48ece201d2cfdd922fb0427b17
livekit=2.26.3
livekit_sha512=28249b83cf932cf8d3326191b36a2b9299ea8a0a5185e24eea5fe00668636037d48faa307b6b918bc4fd79151d2a97a7e2e439bbf41bfbdb19f1c904bed277f6


wanted=$(sed -n '/^name = "wasm-bindgen"$/{n;s/version = "\(.*\)"/\1/p}' Cargo.lock)
found=$(wasm-bindgen --version 2>/dev/null | cut -d' ' -f2 || true)
if [ "$found" != "$wanted" ]; then
    echo "wasm-bindgen $wanted is needed (found: ${found:-none}): cargo install wasm-bindgen-cli --version $wanted --locked" >&2
    exit 1
fi

target=$(realpath -m "${CARGO_TARGET_DIR:-target}")
# For the call engine as well, which is a project of its own.
export CARGO_TARGET_DIR=$target

# Small, with only what browsers have: with --all-features the file is one that Chromium refuses to load.
shrink() {
    if command -v wasm-opt > /dev/null; then
        wasm-opt -Os --enable-bulk-memory --enable-nontrapping-float-to-int --enable-sign-ext --enable-mutable-globals \
            --enable-reference-types --enable-multivalue "$1" -o dist/small.wasm
        mv dist/small.wasm "$1"
    else
        echo "wasm-opt isn't installed: $1 stays larger than it could be."
    fi
}

./sdk.sh
cargo build --release --locked --target wasm32-unknown-unknown
wasm-bindgen --target web --no-typescript --out-dir dist "$target/wasm32-unknown-unknown/release/samtal_core.wasm"
shrink dist/samtal_core_bg.wasm

engine=$target/matrix-rust-rtc
if [ "$(git -C "$engine" rev-parse HEAD 2>/dev/null)" != "$engine_commit" ]; then
    git init -q "$engine"
    git -C "$engine" fetch -q --depth 1 https://github.com/element-hq/matrix-rust-rtc "$engine_commit"
    git -C "$engine" checkout -q FETCH_HEAD
fi
cargo build --manifest-path "$engine/Cargo.toml" -p matrix-rtc-wasm --profile wasm-release --locked --target wasm32-unknown-unknown
wasm-bindgen --target web --no-typescript --out-dir dist "$target/wasm32-unknown-unknown/wasm-release/matrix_rtc_wasm.wasm"
shrink dist/matrix_rtc_wasm_bg.wasm
cp "$engine/web/src/matrix-rtc-call.mjs" dist/matrix-rtc-call.js

package=$target/livekit-client-$livekit.tgz
[ -f "$package" ] || curl -fsSL -o "$package" "https://registry.npmjs.org/livekit-client/-/livekit-client-$livekit.tgz"
echo "$livekit_sha512  $package" | sha512sum --check --quiet
tar -xzf "$package" -O package/dist/livekit-client.umd.js | sed '/^\/\/# sourceMappingURL/d' > dist/livekit-client.js
tar -xzf "$package" -O package/dist/livekit-client.e2ee.worker.js | sed '/^\/\/# sourceMappingURL/d' > dist/livekit-e2ee-worker.js
python3 notices.py "$engine" "$package" dist/notices.txt
ls -l dist
