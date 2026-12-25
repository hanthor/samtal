#!/usr/bin/env python3
"""Writes the notices of everything the site is made of: notices.py <call engine's checkout> <LiveKit's package> <file>.

The crates and their licenses come from Cargo, for each of the two WebAssembly files; what else there is, from the list
below. Fails when something says nothing about its license, so that the site never goes out without.
"""
import hashlib
import json
import pathlib
import subprocess
import sys
import tarfile

HERE = pathlib.Path(__file__).resolve().parent
LICENSES = HERE.parent.parent / "app/src/main/assets/licenses"
LICENSE_FILES = ("license", "licence", "copying", "notice", "copyright", "unlicense")

HEAD = """Samtal in the browser
Copyright (c) 2026 the Samtal project
License: AGPL-3.0-only (LICENSE.txt beside this file)
Source: https://github.com/hanthor/samtal

It comes with the following.

Compose Multiplatform, Kotlin's standard library, kotlinx.coroutines, kotlinx.serialization, AndroidX Graphics Shapes,
the Material icons, and the emoji lists of AndroidX Emoji2
Copyright JetBrains s.r.o. and contributors; Copyright The Android Open Source Project; Copyright Google LLC
License: Apache-2.0

Skia and Skiko
Copyright (c) 2011 Google Inc.; Copyright JetBrains s.r.o.
License: BSD-3-Clause (Skia), Apache-2.0 (Skiko)

Google Sans Flex (font/) and the Noto fonts (noto/)
Copyright Google LLC; Copyright The Noto Project Authors
License: OFL-1.1

What webpack put into samtal.js is named in samtal.js.LICENSE.txt.
"""


def crates(manifest: pathlib.Path, name: str) -> list[dict]:
    """The packages linked into crate [name], itself left out: no build scripts, macros' helpers or tests."""
    command = ["cargo", "metadata", "--format-version", "1", "--locked", "--filter-platform", "wasm32-unknown-unknown", "--manifest-path", str(manifest)]
    found = json.loads(subprocess.run(command, check=True, stdout=subprocess.PIPE).stdout)
    packages = {package["id"]: package for package in found["packages"]}
    nodes = {node["id"]: node for node in found["resolve"]["nodes"]}
    root = next(package["id"] for package in found["packages"] if package["name"] == name and package["id"] in found["workspace_members"])
    seen, waiting = {root}, [root]
    while waiting:
        for dependency in nodes[waiting.pop()]["deps"]:
            if dependency["pkg"] not in seen and any(kind["kind"] is None for kind in dependency["dep_kinds"]):
                seen.add(dependency["pkg"])
                waiting.append(dependency["pkg"])
    return [packages[found] for found in seen - {root}]


def texts(package: dict) -> list[str]:
    folder = pathlib.Path(package["manifest_path"]).parent
    files = [file for file in folder.iterdir() if file.is_file() and file.name.lower().startswith(LICENSE_FILES)]
    if package["license_file"]:
        files.append(folder / package["license_file"])
    return [file.read_text(encoding="utf-8", errors="replace").strip() for file in sorted(set(files))]


def notices(packages: list[dict]) -> str:
    """One line for each crate; then each license text once, after the crates that carry it."""
    unique = {(package["name"], package["version"]): package for package in packages}
    lines, carried = [], {}
    for (name, version), package in sorted(unique.items()):
        found = texts(package)
        if not package["license"] and not found:
            raise SystemExit(f"{name} {version} doesn't say what its license is")
        lines.append(f"- {name} {version}: {package['license'] or 'see its text below'}" + (f" ({package['repository']})" if package.get("repository") else ""))
        for text in found:
            key = hashlib.sha256(" ".join(text.split()).encode()).hexdigest()
            carried.setdefault(key, (text, []))[1].append(f"{name} {version}")
    parts = ["\n".join(lines)]
    for text, names in carried.values():
        parts.append(f"{'=' * 80}\n{', '.join(names)}\n{'=' * 80}\n\n{text}")
    return "\n\n".join(parts)


def main(engine: str, livekit: str, target: str) -> None:
    linked = crates(HERE / "Cargo.toml", "samtal-core") + crates(pathlib.Path(engine) / "Cargo.toml", "matrix-rtc-wasm")
    with tarfile.open(livekit) as package:
        about = json.load(package.extractfile("package/package.json"))
        license_text = package.extractfile("package/LICENSE").read().decode().strip()
    commit = subprocess.run(["git", "-C", engine, "rev-parse", "HEAD"], check=True, stdout=subprocess.PIPE, text=True).stdout.strip()
    parts = [
        HEAD,
        f"LiveKit's client {about['version']} (livekit-client.js, livekit-e2ee-worker.js)\nSource: https://github.com/livekit/client-sdk-js\nLicense: {about['license']}\n\n{license_text}",
        "Rust crates in samtal_core_bg.wasm and matrix_rtc_wasm_bg.wasm\n"
        "The Matrix SDK carries a change by the Samtal project (web/core/many-chats.patch); the call engine, matrix-rust-rtc, is\n"
        f"used under the AGPL: https://github.com/element-hq/matrix-rust-rtc/tree/{commit}\n"
        "A crate that offers a choice of licenses is used under any that fits.\n\n" + notices(linked),
    ]
    for name in ("Apache-2.0", "BSD-3-Clause", "MIT", "MPL-2.0", "OFL-1.1", "Unicode-3.0"):
        parts.append(f"{'=' * 80}\n{name}\n{'=' * 80}\n\n" + (LICENSES / f"{name}.txt").read_text(encoding="utf-8").strip())
    pathlib.Path(target).write_text("\n\n".join(parts) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main(*sys.argv[1:])
