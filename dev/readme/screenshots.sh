#!/usr/bin/env bash
# Renders Send's screens (ShowcaseTest, no emulator needed) and updates the pictures in docs/screenshots and the
# store listing. Needs the Android SDK and Python with Pillow. .github/workflows/screenshots.yml runs it.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
raw="${1:-$(mktemp -d)}"
mkdir -p "$raw"
# --rerun: an up-to-date test task would draw nothing.
"$root/gradlew" -p "$root" --console=plain :app:testDebugUnitTest --rerun --tests '*ShowcaseTest' "-PsendScreenshots=$raw"
python3 "$root/dev/readme/frame.py" "$raw" "$root"
