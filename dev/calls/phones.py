#!/usr/bin/env python3
"""Times calls between two phones that are plugged into this computer, the same way for every app.

    dev/calls/phones.py check                                    what is plugged in, and whether it can be measured
    dev/calls/phones.py time --app Signal --network home ...     makes calls and adds their times to calls.jsonl
    dev/calls/phones.py sum calls.jsonl                          the apps side by side, as Markdown
    dev/calls/phones.py events [--serial <phone>]                what a phone says about its latest calls

Nothing is installed on the phones and no app has to cooperate. A phone's own system tells when a call's notification was
posted, when the ringtone started and when the microphone was switched on; the touch screen tells when somebody tapped;
and with --sound, headphones and a microphone tell when one is really heard on the other phone (sound.py).

The first call is made by hand. The later ones repeat its taps. dev/calls/README.md says how to set the phones up.
"""
import argparse
import datetime
import json
import pathlib
import re
import statistics
import subprocess
import sys
import threading
import time
from collections import defaultdict
from dataclasses import asdict, dataclass

PACKAGES = {
    "Samtal": "io.github.hanthor.samtal",
    "Element X": "io.element.android.x",
    "Element Web": "com.android.chrome",
    "Signal": "org.thoughtcrime.securesms",
    "WhatsApp": "com.whatsapp",
}
# What Samtal was called until 0.1.0-rc.36.
FORMER_NAMES = {"Send": "Samtal"}

# What is compared, in the order in which it happens. The first word says who waits.
TIMES = {
    "notified": "Tap on Call until the other phone shows it",
    "ringing": "Tap on Call until the other phone rings",
    "microphones": "Tap on Answer until both microphones are on",
    "heard": "Tap on Answer until the other is heard",
    "delay": "From mouth to ear during the call",
}


@dataclass
class Event:
    at: float  # In the phone's own time, seconds since 1970.
    what: str  # notification, ringtone, voice, microphone on, microphone off
    package: str = ""


@dataclass
class Touch:
    down: float
    up: float
    start: tuple
    end: tuple


# --- What a phone says about itself ---------------------------------------------------------------------------------

_LOGGED = re.compile(r"^\s*(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d):(\d{3}) (.*)$")
_NEW_PLAYER = re.compile(r"new player piid:(\d+) uid/pid:\d+/\d+(?: package:(\S+))? .*?usage=(\w+)")
_USED_FOR = re.compile(r"player piid:(\d+) new AudioAttributes:.*?usage=(\w+)")
_PLAYER = re.compile(r"player piid:(\d+) event:started")
_RECORDING = re.compile(r"rec (start|stop|release) riid:(-?\d+) uid:(-?\d+).*?(?: pack:(\S+))?$")
_NOTIFICATION = re.compile(r"^\s*(\d+\.\d+)\s.*?notification_enqueue\s*: \[\d+,\d+,([\w.]+),.*category=call\b")


def audio_events(dump, year, zone):
    """Players and microphones from `dumpsys audio`, whose times have neither a year nor a zone."""
    events, usages, recording = [], {}, {}
    for line in dump.splitlines():
        logged = _LOGGED.match(line)
        if not logged:
            continue
        *parts, thousandths = map(int, logged.groups()[:6])
        try:
            at = datetime.datetime(year, *parts, thousandths * 1000, tzinfo=zone).timestamp()
        except ValueError:
            continue
        text = logged.group(7)
        if new := _NEW_PLAYER.search(text):
            usages[new.group(1)] = (new.group(3), new.group(2) or "")
        elif changed := _USED_FOR.search(text):
            # Android's own ringtone player says only afterwards what it is for.
            usages[changed.group(1)] = (changed.group(2), usages.get(changed.group(1), ("", ""))[1])
        elif started := _PLAYER.search(text):
            usage, package = usages.get(started.group(1), ("", ""))
            if usage == "USAGE_NOTIFICATION_RINGTONE":
                events.append(Event(at, "ringtone", package))
            elif usage == "USAGE_VOICE_COMMUNICATION":
                events.append(Event(at, "voice", package))
        elif changed := _RECORDING.search(text):
            what, record, _, package = changed.groups()
            if what == "start":
                recording[record] = package or ""
                events.append(Event(at, "microphone on", package or ""))
            elif record in recording:
                events.append(Event(at, "microphone off", recording.pop(record)))
    return sorted(events, key=lambda event: event.at)


def notification_events(log):
    """Notifications of incoming calls from `logcat -b events -v epoch`."""
    found = filter(None, map(_NOTIFICATION.match, log.splitlines()))
    return [Event(float(match.group(1)), "notification", match.group(2)) for match in found]


class Touches:
    """Puts together what `getevent -l` says about the touch screen, in pixels."""

    def __init__(self, span, size):
        self.span, self.size = span, size
        self.done, self.down = [], None
        self.start = self.x = self.y = None

    def feed(self, line, at):
        words = line.split()
        if len(words) < 3:
            return
        name, value = words[-2:]
        if name == "ABS_MT_POSITION_X":
            self.x = int(value, 16)
        elif name == "ABS_MT_POSITION_Y":
            self.y = int(value, 16)
        elif (name, value) == ("BTN_TOUCH", "DOWN") or name == "ABS_MT_TRACKING_ID" and value != "ffffffff":
            if self.down is None:
                self.down, self.start = at, None
        elif (name, value) == ("BTN_TOUCH", "UP") or name == "ABS_MT_TRACKING_ID":
            if self.down is not None and self.x is not None and self.y is not None:
                self.done.append(Touch(self.down, at, self.start or self._pixels(), self._pixels()))
            self.down = None
        elif name == "SYN_REPORT" and self.down is not None and self.start is None and None not in (self.x, self.y):
            self.start = self._pixels()

    def _pixels(self):
        return tuple(round(at * size / (span + 1)) for at, size, span in zip((self.x, self.y), self.size, self.span))


class Phone:
    def __init__(self, serial):
        self.serial = serial
        self.name = self.shell("getprop ro.product.model").strip()
        self.android = self.shell("getprop ro.build.version.release").strip()
        # One that stays open: starting a shell anew takes longer than what is measured.
        self.open = subprocess.Popen(["adb", "-s", serial, "shell"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1)
        self.touches = None

    def shell(self, command):
        return subprocess.run(["adb", "-s", self.serial, "shell", command], capture_output=True, text=True, timeout=60).stdout

    def _ask(self, command):
        self.open.stdin.write(command + "\n")
        self.open.stdin.flush()
        return self.open.stdout.readline().strip()

    def clock(self):
        """(how far the phone's clock is ahead of the computer's, how wrong that can be), in seconds."""
        asked = []
        for _ in range(15):
            before = time.time()
            says = float(self._ask("echo $EPOCHREALTIME"))
            after = time.time()
            asked.append((after - before, says - (before + after) / 2))
        took, ahead = min(asked)
        return ahead, took / 2

    def events(self, since=0.0):
        """What happened after [since], in the computer's time."""
        ahead, _ = self.clock()
        year, zone = self.shell("date '+%Y %z'").split()
        offset = datetime.timedelta(hours=int(zone[1:3]), minutes=int(zone[3:5])) * (-1 if zone[0] == "-" else 1)
        events = audio_events(self.shell("dumpsys audio"), int(year), datetime.timezone(offset))
        events += notification_events(self.shell("logcat -d -b events -v epoch -s notification_enqueue"))
        for event in events:
            event.at -= ahead
        return sorted((event for event in events if event.at >= since), key=lambda event: event.at)

    def watch_touches(self):
        limits = re.findall(r"ABS_MT_POSITION_([XY])\s.*?max (\d+)", self.shell("getevent -lp"))
        size = re.findall(r"(\d+)x(\d+)", self.shell("wm size"))
        if len(limits) < 2 or not size:
            sys.exit(f"{self.name}: can't read the touch screen.")
        self.touches = Touches([int(dict(limits)[axis]) for axis in "XY"], list(map(int, size[-1])))
        # With a terminal of its own, or the lines arrive in heaps.
        reader = subprocess.Popen(["adb", "-s", self.serial, "shell", "-tt", "getevent", "-l"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, text=True, errors="replace")

        def read():
            for line in reader.stdout:
                self.touches.feed(line, time.time())
        threading.Thread(target=read, daemon=True).start()

    def repeat(self, touches):
        """Makes the same touches again, as far apart as they were; when the last one ended, in the computer's time."""
        ended = previous = None
        for touch in touches:
            if previous:
                time.sleep(max(0.0, touch.down - previous.up))
            held = max(1, round((touch.up - touch.down) * 1000))
            still = all(abs(to - since) < 20 for since, to in zip(touch.start, touch.end))
            how = "tap %d %d" % tuple(touch.start) if still and held < 400 else "swipe %d %d %d %d %d" % (*touch.start, *touch.end, held)
            says = float(self._ask(f"input {how} >/dev/null 2>&1; echo $EPOCHREALTIME"))
            ended, previous = says - self.clock()[0], touch
        return ended

    def prepare(self, state, package):
        """Leaves the app as it is when a call surprises somebody."""
        self.shell("input keyevent HOME")
        time.sleep(1.5)
        if state in ("closed", "asleep"):
            self.shell(f"am kill {package}")
        if state == "asleep":
            # A phone that charges never dozes.
            self.shell("dumpsys battery unplug; input keyevent SLEEP; dumpsys deviceidle force-idle")
        time.sleep(1.5)

    def restore(self):
        self.shell("dumpsys deviceidle unforce; dumpsys battery reset")

    def version(self, package):
        found = re.search(r"versionName=(\S+)", self.shell(f"dumpsys package {package}"))
        return found.group(1) if found else None


def phones():
    listed = subprocess.run(["adb", "devices"], capture_output=True, text=True).stdout.splitlines()[1:]
    states = dict(line.split("\t")[:2] for line in listed if "\t" in line)
    for serial, state in states.items():
        if state != "device":
            print(f"{serial}: {state}. Unlock it and allow this computer to debug it.", file=sys.stderr)
    return [serial for serial, state in states.items() if state == "device"]


# --- One call -------------------------------------------------------------------------------------------------------

def first(events, what, since=0.0, package=None):
    named = [event for event in events if event.what == what and event.at >= since]
    # Some makers' phones don't say whose a player is.
    return next((event.at for event in named if not package or not event.package or event.package == package), None)


def wait_for(look, seconds):
    until = time.time() + seconds
    while time.time() < until:
        if found := look():
            return found
        time.sleep(0.3)
    return None


def since_tap(tap, *times):
    return round((max(times) - tap) * 1000) if tap and all(times) else None


class Rig:
    def __init__(self, caller, called, package, state, sound):
        self.caller, self.called, self.package, self.state, self.sound = caller, called, package, state, sound
        self.taps = {}

    def _tap(self, phone, what, please, happened, seconds=90):
        """[what] is tapped: by hand and remembered, or as it was before. Returns when, and what [happened] says after."""
        if what in self.taps:
            tapped = phone.repeat(self.taps[what])
            return tapped, wait_for(lambda: happened(tapped), seconds)
        asked = time.time()
        print(f"  {please}", flush=True)
        after = wait_for(lambda: phone.touches.done and phone.touches.done[-1].up > asked and happened(asked), seconds)
        made = [touch for touch in phone.touches.done if touch.up > asked and (not after or touch.up < after)]
        if not made or not after:
            return None, after
        self.taps[what] = made
        return made[-1].up, after

    def call(self, number):
        called, caller, package = self.called, self.caller, self.package
        called.prepare(self.state, package)
        # Which of the two speaks takes turns.
        speaker = "caller" if number % 2 == 0 else "called"
        listening = self.sound and self.sound.Listening(left=speaker == "caller")
        if listening:
            time.sleep(1.5)

        def rings(since):
            events = called.events(since)
            return first(events, "notification", package=package) or first(events, "ringtone")

        tapped, _ = self._tap(caller, "call", f"Tap Call on the {caller.name}. Touch nothing else on it.", rings)
        if not tapped:
            if listening:
                listening.finish()
            return {"failed": "it didn't ring"}
        time.sleep(2)
        rang = called.events(tapped)
        answered, _ = self._tap(
            called, "answer", f"Answer on the {called.name}.",
            lambda since: first(called.events(since), "microphone on", package=package))
        result = {
            "notified": since_tap(tapped, first(rang, "notification", package=package)),
            "ringing": since_tap(tapped, first(rang, "ringtone")),
            "speaker": speaker,
        }
        if not answered:
            result["failed"] = "it wasn't answered"
        time.sleep(8)
        if answered:
            microphones = [first(phone.events(tapped), "microphone on", package=package) for phone in (caller, called)]
            result["microphones"] = since_tap(answered, answered, *microphones)
        if listening:
            found = listening.finish()
            if found and answered:
                result["heard"] = since_tap(answered, found[0])
                result["delay"] = round(found[1] * 1000) if found[1] else None
            else:
                result.setdefault("failed", "nothing was heard")
        self._tap(caller, "hang up", f"Hang up on the {caller.name}.", lambda since: first(caller.events(since), "microphone off", package=package), 45)
        result["clocks"] = [round(phone.clock()[1] * 1000, 1) for phone in (caller, called)]
        if package == PACKAGES["Samtal"]:
            result["steps"] = [phone.shell("logcat -d -v epoch -s SendCallTiming | tail -n 60") for phone in (caller, called)]
        return result


# --- Commands -------------------------------------------------------------------------------------------------------

def check(_):
    serials = phones()
    if not serials:
        sys.exit("No phone is plugged in.")
    for serial in serials:
        phone = Phone(serial)
        ahead, wrong = phone.clock()
        print(f"{phone.name} ({serial}), Android {phone.android}: its clock is {ahead * 1000:+.0f} ms off, known to {wrong * 1000:.1f} ms")
        for app, package in PACKAGES.items():
            print(f"  {app}: {phone.version(package) or 'not installed'}")
        seen = "readable" if "playback activity" in phone.shell("dumpsys audio").lower() else "NOT readable: only the notification can be timed"
        print(f"  Sound: {seen}")
        phone.watch_touches()
    print("Good to go." if len(serials) == 2 else f"{len(serials)} plugged in; a call takes two.")


def measure(arguments):
    serials = phones()
    if len(serials) != 2:
        sys.exit(f"A call takes two phones; {len(serials)} are plugged in.")
    caller = arguments.caller or serials[0]
    if caller not in serials:
        sys.exit(f"{caller} isn't plugged in.")
    arguments.app = FORMER_NAMES.get(arguments.app, arguments.app)
    package = arguments.package or PACKAGES.get(arguments.app)
    if not package:
        sys.exit(f"Which package is {arguments.app}? Add --package.")
    sound = None
    if arguments.sound:
        import sound
    caller, called = Phone(caller), Phone(next(serial for serial in serials if serial != caller))
    about = {
        "app": arguments.app, "network": arguments.network, "server": arguments.server, "state": arguments.state,
        "caller": caller.name, "called": called.name, "versions": [phone.version(package) for phone in (caller, called)],
    }
    for phone in (caller, called):
        phone.watch_touches()
    print(f"{caller.name} calls {called.name} with {arguments.app}. Open their conversation on the {caller.name}.")
    input("Press Enter when it is open. ")
    rig = Rig(caller, called, package, arguments.state, sound)
    try:
        with open(arguments.results, "a") as results:
            for number in range(arguments.rounds):
                print(f"Call {number + 1} of {arguments.rounds}", flush=True)
                result = rig.call(number)
                results.write(json.dumps({**about, "round": number, "at": round(time.time()), **result}) + "\n")
                results.flush()
                print("  " + ", ".join(f"{name} {result[name]} ms" for name in TIMES if result.get(name) is not None) + ("  " + result["failed"] if "failed" in result else ""))
                time.sleep(4)
    finally:
        called.restore()


def summary(lines):
    calls = [json.loads(line) for line in lines if line.strip()]
    apps = list(dict.fromkeys((call["app"], call.get("server") or "") for call in calls))
    where = list(dict.fromkeys((call["network"], call["state"]) for call in calls))
    found = defaultdict(list)
    for call in calls:
        for name in TIMES:
            if call.get(name) is not None:
                found[(call["app"], call.get("server") or ""), (call["network"], call["state"]), name].append(call[name])
    text = ["| | Network | Other phone | " + " | ".join(f"{app} ({server})" if server else app for app, server in apps) + " |"]
    text.append("|" + " --- |" * (3 + len(apps)))
    for name, words in TIMES.items():
        for place in where:
            cells = []
            for app in apps:
                times = found[app, place, name]
                cells.append(f"{round(statistics.median(times))} ({min(times)} to {max(times)})" if times else "–")
            if any(cell != "–" for cell in cells):
                text.append("| " + " | ".join([words, *place, *cells]) + " |")
    text += ["", "Medians in milliseconds, with the fastest and the slowest call.", ""]
    for app, server in apps:
        made = [call for call in calls if (call["app"], call.get("server") or "") == (app, server)]
        failed = [call["failed"] for call in made if "failed" in call]
        text.append(f"- {app}{f' ({server})' if server else ''}: {len(made)} calls" + (f", {len(failed)} failed ({', '.join(sorted(set(failed)))})" if failed else ""))
    return "\n".join(text)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(required=True)
    commands.add_parser("check").set_defaults(run=check)
    timing = commands.add_parser("time")
    timing.add_argument("--app", required=True, help="Samtal, Element X, Element Web, Signal, WhatsApp or another name")
    timing.add_argument("--package", help="the app's package, for another one")
    timing.add_argument("--network", required=True, help="what the phones are connected through, in a word")
    timing.add_argument("--server", default="", help="the Matrix server, where there is a choice")
    timing.add_argument("--state", choices=["background", "closed", "asleep"], default="background", help="the called phone, before the call")
    timing.add_argument("--caller", help="the serial number of the phone that calls")
    timing.add_argument("--rounds", type=int, default=10)
    timing.add_argument("--sound", action="store_true", help="listen when one is heard: headphones and a microphone")
    timing.add_argument("--results", default="calls.jsonl")
    timing.set_defaults(run=measure)
    summing = commands.add_parser("sum")
    summing.add_argument("results", nargs="+")
    summing.set_defaults(run=lambda arguments: print(summary(line for path in arguments.results for line in pathlib.Path(path).read_text().splitlines())))
    showing = commands.add_parser("events")
    showing.add_argument("--serial")
    showing.set_defaults(run=lambda arguments: [print(json.dumps(asdict(event))) for event in Phone(arguments.serial or phones()[0]).events()])
    arguments = parser.parse_args()
    arguments.run(arguments)


if __name__ == "__main__":
    main()
