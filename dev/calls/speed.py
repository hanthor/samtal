#!/usr/bin/env python3
"""Sums up what dev/calls/speed.sh measured, as Markdown: the times that matter to people, then every step.

    dev/calls/speed.py <results directory> [<name of the build before> <name of the build after>]

Times are medians in milliseconds. The first call after Send was started is told apart from the later ones.
"""
import json
import pathlib
import re
import statistics
import sys
from collections import defaultdict

LINE = re.compile(r"\bSendCallSpeed\s*: (\{.*\})\s*$")
NAME = re.compile(r"(?P<build>.+)-(?P<delay>\d+)-(?P<turn>\d+)-(?P<test>\w+)")

# What a person waits for: the measurement, its step, and how to say it.
HEADLINES = [
    ("calling", "ring sent", "Tap on Call until the ring is on its way"),
    ("calling", "media server connected", "Tap on Call until the caller can be heard"),
    ("ringing, Send in the background", "ringing", "Ring sent until the phone rings, Send in the background"),
    ("ringing, Send closed", "ringing", "Push received until the phone rings, Send closed"),
    ("answering", "others' media decrypted", "Tap on Answer until the caller is heard"),
    ("answering", "media server connected", "Tap on Answer until the caller hears back"),
]


def read(directory):
    """{(what, delay, first): {build: {step: [ms, ...]}}}"""
    found = defaultdict(lambda: defaultdict(lambda: defaultdict(list)))
    for path in sorted(pathlib.Path(directory).glob("*.log")):
        name = NAME.fullmatch(path.stem)
        if not name:
            continue
        for line in path.read_text(errors="replace").splitlines():
            match = LINE.search(line)
            if not match:
                continue
            measured = json.loads(match.group(1))
            steps = found[measured["what"], int(name["delay"]), measured["round"] == 0][name["build"]]
            for step, at in measured["steps"].items():
                steps[step].append(at)
    return found


def median(values):
    return round(statistics.median(values)) if values else None


def cell(value):
    return "–" if value is None else str(value)


def change(before, after):
    if before is None or after is None:
        return ""
    return f"{after - before:+d} ({(after - before) / before:+.0%})" if before > 0 else f"{after - before:+d}"


def headlines(found, before, after):
    builds = [before, after] if before else [after]
    lines = ["| | Round trip | Call | " + " | ".join(builds) + (" | Change |" if before else " |")]
    lines.append("|" + " --- |" * (3 + len(builds) + bool(before)))
    delays = sorted({delay for _, delay, _ in found})
    for what, step, words in HEADLINES:
        for delay in delays:
            for first in (True, False):
                builds_found = found.get((what, delay, first), {})
                times = [median(builds_found.get(build, {}).get(step, [])) for build in builds]
                if not any(time is not None for time in times):
                    continue
                row = [words, f"{delay} ms", "first" if first else "later", *map(cell, times)]
                lines.append("| " + " | ".join(row + ([change(*times)] if before else [])) + " |")
    return lines


def steps(found, builds):
    lines = []
    for what, delay, first in sorted(found, key=lambda key: (key[0], key[1], not key[2])):
        measured = found[what, delay, first]
        rounds = ", ".join(f"{build}: {max(map(len, measured[build].values()))}" for build in builds if measured.get(build))
        lines += ["", f"**{what}, {delay} ms, {'first' if first else 'later'}** (rounds: {rounds})", ""]
        lines += ["| Step | " + " | ".join(f"{build} (range)" for build in builds) + " |", "|" + " --- |" * (1 + len(builds))]
        names = {step for build in builds for step in measured.get(build, {})}
        last = builds[-1]

        def when(step):
            return next((median(measured[build][step]) for build in (last, *builds) if measured.get(build, {}).get(step)), 0)

        for step in sorted(names, key=lambda step: (when(step), step)):
            cells = []
            for build in builds:
                times = measured.get(build, {}).get(step, [])
                cells.append(f"{median(times)} ({min(times)} to {max(times)})" if times else "–")
            lines.append(f"| {step} | " + " | ".join(cells) + " |")
    return lines


def main(arguments):
    found = read(arguments[0])
    if not found:
        sys.exit("Nothing was measured.")
    names = sorted({build for builds in found.values() for build in builds})
    before, after = arguments[1:3] if len(arguments) >= 3 else (None, names[-1])
    if before not in names:
        before = None
    print("## How fast calls are\n\nMedians in milliseconds, on an emulator with the backend beside it.\n")
    print("\n".join(headlines(found, before, after)))
    print("\n<details><summary>Every step</summary>")
    print("\n".join(steps(found, [before, after] if before else [after])))
    print("\n</details>")


if __name__ == "__main__":
    main(sys.argv[1:])
