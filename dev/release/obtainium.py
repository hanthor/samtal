#!/usr/bin/env python3
"""Prints the "Get it on Obtainium" link used in the README and the release notes.

It opens Obtainium with Samtal filled in: this repository's releases, candidates included, the APK for the phone's
processor, and only files signed with Send's own key (names without "UNOFFICIAL").
"""
import json
import urllib.parse

APK_FILTER = r"^Send-[0-9.]+(-rc\.[0-9]+)?-(arm64-v8a|armeabi-v7a|x86_64)\.apk$"


def app():
    settings = {
        "includePrereleases": True,
        "fallbackToOlderReleases": True,
        "apkFilterRegEx": APK_FILTER,
        "autoApkFilterByArch": True,
        "versionExtractionRegEx": r"^v(.+)$",
        "matchGroupToUse": "1",
        "versionDetection": True,
        "about": "End-to-end encrypted Matrix messages and calls that look at home on Android.",
    }
    return {
        "id": "io.github.hanthor.samtal",
        "url": "https://github.com/hanthor/send-android",
        "author": "hanthor",
        "name": "Samtal",
        "preferredApkIndex": 0,
        # Obtainium reads this one as text that holds JSON.
        "additionalSettings": json.dumps(settings, separators=(",", ":")),
    }


def link():
    deep = "obtainium://app/" + urllib.parse.quote(json.dumps(app(), separators=(",", ":")), safe="")
    # GitHub doesn't link to obtainium:// addresses; Obtainium's own page passes them on.
    return "https://apps.obtainium.imranr.dev/redirect?r=" + urllib.parse.quote(deep, safe="")


if __name__ == "__main__":
    print(link())
