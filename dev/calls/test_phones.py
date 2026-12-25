"""Unit tests for phones.py and sound.py (stdlib unittest, no phone).

    python3 -m unittest discover -s dev/calls -p 'test_*.py'
"""
import argparse
import datetime
import json
import pathlib
import random
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import phones  # noqa: E402
import sound  # noqa: E402

CENTRAL = datetime.timezone(datetime.timedelta(hours=-6))

# As Android 15 and later write it (PlaybackActivityMonitor, RecordingActivityMonitor); newer ones name the package.
DUMP = """
Events log: playback activity as reported through PlayerBase
12-23 12:00:00:590 new player piid:31 uid/pid:10133/2211 package:com.android.systemui type:android.media.MediaPlayer attr:AudioAttributes: usage=USAGE_UNKNOWN content=CONTENT_TYPE_UNKNOWN flags=0x800 tags= bundle=null session:81
12-23 12:00:00:591 player piid:31 new AudioAttributes:AudioAttributes: usage=USAGE_NOTIFICATION_RINGTONE content=CONTENT_TYPE_SONIFICATION flags=0x800 tags= bundle=null
12-23 12:00:01:300 player piid:31 event:started
12-23 12:00:01:320 port updated portId:226 mapped to player piid:31
12-23 12:00:04:000 new player piid:39 uid/pid:10201/4711 type:android.media.AudioTrack attr:AudioAttributes: usage=USAGE_VOICE_COMMUNICATION content=CONTENT_TYPE_SPEECH flags=0x0 tags= bundle=null
12-23 12:00:04:100 player piid:39 event:started
12-23 12:00:04:120 player piid:31 event:stopped

Events log: recording activity received by AudioService
12-23 12:00:03:900 rec start riid:47 uid:10201 session:97 src:VOICE_COMMUNICATION not silenced pack:io.github.hanthor.samtal
12-23 12:00:03:950 rec update riid:47 uid:10201 session:97 src:VOICE_COMMUNICATION not silenced pack:io.github.hanthor.samtal
12-23 12:00:20:000 rec stop riid:47 uid:-1 session:-1 src:AUDIO_SOURCE_INVALID not silenced
12-23 12:00:20:001 rec release riid:47 uid:-1 session:-1 src:AUDIO_SOURCE_INVALID not silenced
"""

LOG = (
    "         1798048801.100  1000  1520  1933 I notification_enqueue: [10201,4711,io.github.hanthor.samtal,7,!a:b,0,"
    "Notification(channel=calls shortcut=null contentView=null vibrate=null sound=null defaults= flags=INSISTENT color=0x00000000 category=call actions=2 vis=PRIVATE),0,0]\n"
    "         1798048801.900  1000  1520  1933 I notification_enqueue: [10099,811,com.example.mail,1,NULL,0,"
    "Notification(channel=mail shortcut=null contentView=null vibrate=null sound=null defaults= flags= color=0x00000000 vis=PRIVATE),0,0]\n"
)


class EventsTest(unittest.TestCase):
    def test_sound_and_microphone(self):
        events = phones.audio_events(DUMP, 2026, CENTRAL)
        self.assertEqual(["ringtone", "microphone on", "voice", "microphone off"], [event.what for event in events])
        self.assertEqual("io.github.hanthor.samtal", events[1].package)
        self.assertAlmostEqual(datetime.datetime(2026, 12, 23, 18, 0, 1, 300_000, datetime.timezone.utc).timestamp(), events[0].at, 3)

    def test_only_calls_count_as_notifications(self):
        self.assertEqual([phones.Event(1798048801.1, "notification", "io.github.hanthor.samtal")], phones.notification_events(LOG))

    def test_touches(self):
        touches = phones.Touches((1079, 2399), (1080, 2400))
        lines = """
            /dev/input/event2: EV_ABS       ABS_MT_TRACKING_ID   00000a01
            /dev/input/event2: EV_KEY       BTN_TOUCH            DOWN
            /dev/input/event2: EV_ABS       ABS_MT_POSITION_X    00000064
            /dev/input/event2: EV_ABS       ABS_MT_POSITION_Y    000000c8
            /dev/input/event2: EV_SYN       SYN_REPORT           00000000
            /dev/input/event2: EV_ABS       ABS_MT_POSITION_Y    00000320
            /dev/input/event2: EV_SYN       SYN_REPORT           00000000
            /dev/input/event2: EV_ABS       ABS_MT_TRACKING_ID   ffffffff
            /dev/input/event2: EV_KEY       BTN_TOUCH            UP
            /dev/input/event2: EV_SYN       SYN_REPORT           00000000
            /dev/input/event2: EV_ABS       ABS_MT_TRACKING_ID   00000a02
            /dev/input/event2: EV_KEY       BTN_TOUCH            DOWN
            /dev/input/event2: EV_SYN       SYN_REPORT           00000000
            /dev/input/event2: EV_ABS       ABS_MT_TRACKING_ID   ffffffff
        """
        for number, line in enumerate(lines.splitlines()):
            touches.feed(line, float(number))
        # The second one is where the first ended: the screen only reports what changes.
        self.assertEqual([((100, 200), (100, 800)), ((100, 800), (100, 800))], [(touch.start, touch.end) for touch in touches.done])


class FakePhone:
    """Behaves like a phone in a call, in the computer's time."""

    def __init__(self, name):
        self.name, self.happened, self.touches = name, [], phones.Touches((1, 1), (1, 1))

    def events(self, since=0.0):
        return [event for event in self.happened if event.at >= since]

    def prepare(self, state, package): pass

    def clock(self): return 0.0, 0.001


class CallTest(unittest.TestCase):
    def test_times_count_from_the_taps(self):
        now = [1000.0]
        self.patch(phones.time, "time", lambda: now[0])
        self.patch(phones.time, "sleep", lambda seconds: now.__setitem__(0, now[0] + seconds))
        caller, called = FakePhone("A"), FakePhone("B")

        def tap(phone, at, *events):
            phone.touches.done.append(phones.Touch(at - 0.05, at, (1, 1), (1, 1)))
            return events
        package = "org.thoughtcrime.securesms"
        tap(caller, 1004.0)
        called.happened += [phones.Event(1004.7, "notification", package), phones.Event(1004.9, "ringtone")]
        caller.happened += [phones.Event(1004.2, "microphone on", package), phones.Event(1030.0, "microphone off", package)]
        tap(called, 1009.0)
        called.happened += [phones.Event(1009.4, "microphone on", package)]
        rig = phones.Rig(caller, called, package, "background", None)
        real = phones.Rig._tap

        def happening(rig_, phone, what, please, happened, seconds=90):
            # Events lie in the future of the fake clock until it gets there.
            return real(rig_, phone, what, please, lambda since: (lambda at: at if at and at <= now[0] else None)(happened(since)), seconds)
        self.patch(phones.Rig, "_tap", happening)
        result = rig.call(0)
        self.assertEqual((700, 900, 400), (result["notified"], result["ringing"], result["microphones"]))
        self.assertNotIn("failed", result)

    def patch(self, owner, name, value):
        before = getattr(owner, name)
        setattr(owner, name, value)
        self.addCleanup(setattr, owner, name, before)


class NamesTest(unittest.TestCase):
    def test_samtal_is_measured_under_its_old_name_too(self):
        asked = []

        class Asked(Exception): pass

        def phone(serial):
            asked.append(serial)
            raise Asked
        for name, value in (("phones", lambda: ["1", "2"]), ("Phone", phone)):
            self.addCleanup(setattr, phones, name, getattr(phones, name))
            setattr(phones, name, value)
        for name in ("Samtal", "Send"):
            arguments = argparse.Namespace(app=name, package=None, caller=None, sound=False)
            # It gets as far as the phones: the app is known.
            self.assertRaises(Asked, phones.measure, arguments)
            self.assertEqual("Samtal", arguments.app)
        self.assertEqual("io.github.hanthor.samtal", phones.PACKAGES["Samtal"])


class SummaryTest(unittest.TestCase):
    def test_apps_side_by_side(self):
        call = {"server": "", "network": "home", "state": "closed"}
        lines = [json.dumps({**call, "app": app, **times}) for app, times in [
            ("Samtal", {"ringing": 2100}), ("Samtal", {"ringing": 1900}), ("Samtal", {"failed": "it didn't ring"}), ("Signal", {"ringing": 900}),
        ]]
        text = phones.summary(lines)
        self.assertIn("| | Network | Other phone | Samtal | Signal |", text)
        self.assertIn("| Tap on Call until the other phone rings | home | closed | 2000 (1900 to 2100) | 900 (900 to 900) |", text)
        self.assertIn("- Samtal: 3 calls, 1 failed (it didn't ring)", text)


class SoundTest(unittest.TestCase):
    """The code through a make-believe room: the headphones' own sound, then the call's, and noise over both."""

    def recording(self, headphones, call, delay, since, seconds=16):
        spoken, chance = sound.tones(seconds), random.Random(7)
        late, later = round(0.1 * sound.RATE), round((0.1 + delay) * sound.RATE)
        begins = round(since * sound.RATE)
        return [
            chance.gauss(0, 0.02)
            + (headphones * spoken[at - late] if at >= late else 0)
            + (call * spoken[at - later] if at >= max(later, begins) else 0)
            for at in range(len(spoken))
        ]

    def test_hears_when_the_call_begins_and_how_late_it_is(self):
        first, delay = sound.heard(self.recording(0.05, 0.3, 0.32, 7.0))
        self.assertAlmostEqual(7.0, first, delta=0.06)
        self.assertAlmostEqual(0.32, delay, delta=0.02)

    def test_works_without_the_headphones_being_heard(self):
        first, delay = sound.heard(self.recording(0, 0.3, 0.5, 8.0))
        self.assertAlmostEqual(8.0, first, delta=0.06)
        self.assertIsNone(delay)

    def test_headphones_alone_are_no_call(self):
        self.assertIsNone(sound.heard(self.recording(0.2, 0, 0.3, 0)))

    def test_silence_is_no_call(self):
        self.assertIsNone(sound.heard(self.recording(0, 0, 0.3, 0)))


if __name__ == "__main__":
    unittest.main()
