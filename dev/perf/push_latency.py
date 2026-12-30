#!/usr/bin/env python3
"""Times a pushed message from send to notification on a phone over adb.

For each sample the app's process is closed with `am kill` (never force-stop, which would stop pushes; nothing is
uninstalled or cleared), a test message is sent to a room the phone's account is in, and the stages are read from
logcat. See README.md.
"""

import argparse
import json
import os
import re
import shlex
import statistics
import subprocess
import sys
import time
import urllib.parse
import urllib.request

PACKAGE = "io.github.hanthor.samtal"
# (key, what the table calls it). Each is a moment; a row of the table is the time from the one before it that was seen.
STAGES = [
    ("sent", "server accepted the send"),
    ("woken", "push woke the process"),
    ("app", "Application.onCreate done"),
    ("push", "push handed to the app"),
    ("session", "session restored"),
    ("event", "event fetched"),
    ("notified", "notification posted"),
]
APP_STEPS = {"push received": "push", "session open": "session", "event read": "event"}

LINE = re.compile(r"^\s*(?P<at>\d+\.\d+)\s+(?:\S+\s+)??(?P<pid>\d+)\s+\d+\s+[VDIWEF]\s+(?P<tag>[^:]+?)\s*:\s(?P<text>.*)$")


def parse(log, package=PACKAGE, since=0.0):
    """The first time each stage shows in `logcat -v epoch` output of the main and events buffers, from [since] on."""
    seen = {}
    pids = set()
    lines = sorted(filter(None, map(LINE.match, log.splitlines())), key=lambda m: float(m["at"]))
    for line in lines:
        at, tag, text = float(line["at"]), line["tag"], line["text"]
        if at < since:
            continue
        if tag == "am_proc_start":
            fields = text.strip("[]").split(",")
            if len(fields) > 3 and fields[3] == package:
                pids.add(fields[1])
                seen.setdefault("woken", at)
        elif tag == "notification_enqueue":
            fields = text.strip("[]").split(",")
            if len(fields) > 2 and fields[2] == package and re.search(r"channel=messages\b", text):
                seen.setdefault("notified", at)
        elif line["pid"] in pids:
            if tag == "SendApplication" and "bootstrap" in text:
                seen.setdefault("app", at)
            elif tag == "SamtalPerf" and text.strip() in APP_STEPS:
                seen.setdefault(APP_STEPS[text.strip()], at)
    return seen


def durations(seen, start):
    """Milliseconds each stage took after the one before it that was seen, and the two totals."""
    out = {}
    before = start
    for key, _ in STAGES:
        if key in seen:
            out[key] = round((seen[key] - before) * 1000)
            before = seen[key]
    if "notified" in seen:
        out["total"] = round((seen["notified"] - start) * 1000)
        if "woken" in seen:
            out["wake_to_notified"] = round((seen["notified"] - seen["woken"]) * 1000)
    return out


ROWS = STAGES + [("wake_to_notified", "**wake → notification**"), ("total", "**send → notification**")]


def summarize(samples):
    """Median, worst and count per row over the samples."""
    out = {}
    for key, _ in ROWS:
        values = [s[key] for s in samples if key in s]
        if values:
            out[key] = (round(statistics.median(values)), max(values), len(values))
    return out


def table(runs):
    """A Markdown table of the runs, given as (name, samples) pairs, side by side."""
    summaries = [(name, summarize(samples), len(samples)) for name, samples in runs]
    head = "| stage (ms) |" + "".join(f" {name} median | {name} worst |" for name, _, _ in summaries)
    lines = [head, "|---|" + "---:|---:|" * len(summaries)]
    for key, label in ROWS:
        if not any(key in summary for _, summary, _ in summaries):
            continue
        row = f"| {label} |"
        for _, summary, total in summaries:
            if key in summary:
                median, worst, count = summary[key]
                note = "" if count == total else f" ({count}/{total})"
                row += f" {median}{note} | {worst} |"
            else:
                row += " – | – |"
        lines.append(row)
    return "\n".join(lines)


class Phone:
    def __init__(self, adb, serial):
        self.command = [adb] + (["-s", serial] if serial else [])

    def shell(self, text, check=True):
        done = subprocess.run(self.command + ["shell", text], capture_output=True, text=True, timeout=30)
        if check and done.returncode != 0:
            raise RuntimeError(f"adb shell {text!r}: {done.stderr.strip() or done.returncode}")
        return done.stdout

    def clock_offset(self):
        """Phone's clock minus this computer's, taken from the quickest of a few round trips."""
        tries = []
        for _ in range(5):
            before = time.time()
            there = float(self.shell("date +%s.%N").strip())
            after = time.time()
            tries.append((after - before, there - (before + after) / 2))
        return min(tries)[1]

    def now(self):
        return float(self.shell("date +%s.%N").strip())

    def close_app(self, package):
        """`am kill` closes only a process in the background, so leave the app first."""
        # Not the Home key: on a locked phone it does nothing, and the app stays on top behind the lock screen.
        self.shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")
        for _ in range(20):
            time.sleep(1)
            self.shell(f"am kill {package}")
            if not self.shell(f"pidof {package}", check=False).strip():
                return
        raise RuntimeError(f"{package} is still running: something keeps it in the foreground (a call, live location?)")

    def wakefulness(self):
        """Awake, Dozing or Asleep: runs are only comparable when the screen was the same way."""
        found = re.search(r"mWakefulness=(\w+)", self.shell("dumpsys power | grep -m1 mWakefulness=", check=False))
        return found[1] if found else "unknown"

    def log(self, since):
        out = subprocess.run(
            self.command + ["logcat", "-d", "-b", "main,events", "-v", "epoch", "-T", f"{since:.3f}"],
            capture_output=True, text=True, errors="replace", timeout=30,
        )
        return out.stdout


def send_matrix(config, text):
    """Sends [text] unencrypted to the test room. The token stays in the header and is never printed."""
    room = urllib.parse.quote(config["ROOM"], safe="")
    url = f"{config['HOMESERVER'].rstrip('/')}/_matrix/client/v3/rooms/{room}/send/m.room.message/perf{time.time_ns()}"
    request = urllib.request.Request(
        url,
        data=json.dumps({"msgtype": "m.text", "body": text}).encode(),
        headers={"Authorization": f"Bearer {config['TOKEN']}", "Content-Type": "application/json", "User-Agent": "samtal-perf"},
        method="PUT",
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        response.read()


def load_config(path):
    """KEY=value lines; SEND_COMMAND replaces the built-in sender (for one that encrypts, say)."""
    config = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as file:
            for line in file:
                key, equals, value = line.strip().partition("=")
                if equals and not key.startswith("#"):
                    config[key.strip()] = value.strip()
    for key in ("HOMESERVER", "TOKEN", "ROOM", "SEND_COMMAND"):
        if os.environ.get(f"SAMTAL_PERF_{key}"):
            config[key] = os.environ[f"SAMTAL_PERF_{key}"]
    if not config.get("SEND_COMMAND"):
        missing = [key for key in ("HOMESERVER", "TOKEN", "ROOM") if not config.get(key)]
        if missing:
            raise SystemExit(f"Set {', '.join(missing)} in {path} (see dev/perf/README.md)")
    return config


def sample(phone, config, package, timeout, number):
    phone.close_app(package)
    time.sleep(3)
    offset = phone.clock_offset()
    text = f"perf test {number}"
    screen = phone.wakefulness()
    start = phone.now()
    if config.get("SEND_COMMAND"):
        subprocess.run(shlex.split(config["SEND_COMMAND"]) + [text], check=True, timeout=60)
    else:
        send_matrix(config, text)
    accepted = time.time() + offset
    deadline = time.time() + timeout
    seen = {}
    while "notified" not in seen and time.time() < deadline:
        time.sleep(1)
        seen = parse(phone.log(start), package, since=start)
    seen["sent"] = accepted
    result = durations(seen, start)
    # The push can reach the phone before the send's response is back.
    if seen.get("woken", accepted) < accepted:
        result["woken"] = round((seen["woken"] - start) * 1000)
        result.pop("sent", None)
    result["screen"] = screen
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("-n", "--samples", type=int, default=7)
    parser.add_argument("--pause", type=float, default=30, help="seconds between samples (default 30)")
    parser.add_argument("--timeout", type=float, default=120, help="seconds to wait for a notification")
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"))
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    parser.add_argument("--package", default=PACKAGE)
    parser.add_argument("--config", default=os.path.expanduser("~/.config/samtal-perf.env"))
    parser.add_argument("--name", default="run", help="what this build is called in the table and the file")
    parser.add_argument("--out", help="save the samples as JSON here")
    parser.add_argument("--compare", nargs="+", metavar="JSON", help="print saved runs side by side and stop")
    args = parser.parse_args()

    if args.compare:
        runs = []
        for path in args.compare:
            with open(path, encoding="utf-8") as file:
                saved = json.load(file)
            runs.append((saved["name"], saved["samples"]))
        print(table(runs))
        return

    config = load_config(args.config)
    phone = Phone(args.adb, args.serial)
    samples = []
    for number in range(1, args.samples + 1):
        if number > 1:
            time.sleep(args.pause)
        result = sample(phone, config, args.package, args.timeout, number)
        samples.append(result)
        print(f"sample {number}: {json.dumps(result)}", file=sys.stderr)
        if args.out:
            with open(args.out, "w", encoding="utf-8") as file:
                json.dump({"name": args.name, "samples": samples}, file, indent=1)
    missed = sum("total" not in s for s in samples)
    print(table([(args.name, samples)]))
    if missed:
        print(f"\n{missed} of {len(samples)} never notified within {args.timeout:.0f} s")
        raise SystemExit(1)


if __name__ == "__main__":
    main()
