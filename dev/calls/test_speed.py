"""Unit tests for speed.py (stdlib unittest, no emulator).

    python3 -m unittest discover -s dev/calls -p 'test_*.py'
"""
import contextlib
import importlib.util
import io
import json
import pathlib
import tempfile
import unittest

_spec = importlib.util.spec_from_file_location("speed", pathlib.Path(__file__).with_name("speed.py"))
speed = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(speed)


def line(what, round_, **steps):
    return "  1766513000.123  4711  4712 I SendCallSpeed: " + json.dumps({"what": what, "round": round_, "steps": steps}) + "\n"


class SpeedTest(unittest.TestCase):
    def setUp(self):
        self.results = tempfile.TemporaryDirectory()
        self.addCleanup(self.results.cleanup)
        self.write("before-40-1-calling", line("calling", 0, **{"ring sent": 900}) + "other line\n" + line("calling", 1, **{"ring sent": 500}))
        self.write("before-40-2-calling", line("calling", 0, **{"ring sent": 1100}) + line("calling", 1, **{"ring sent": 520, "connected": 4000}))
        self.write("after-40-1-calling", line("calling", 0, **{"ring sent": 600}) + line("calling", 1, **{"ring sent": 255}))

    def write(self, name, text):
        (pathlib.Path(self.results.name) / f"{name}.log").write_text(text)

    def report(self, *arguments):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            speed.main([self.results.name, *arguments])
        return out.getvalue()

    def test_compares_two_builds(self):
        report = self.report("before", "after")
        self.assertIn("| Tap on Call until the ring is on its way | 40 ms | first | 1000 | 600 | -400 (-40%) |", report)
        self.assertIn("| Tap on Call until the ring is on its way | 40 ms | later | 510 | 255 | -255 (-50%) |", report)
        self.assertIn("| connected | 4000 (4000 to 4000) | – |", report)
        self.assertIn("**calling, 40 ms, first** (rounds: before: 2, after: 1)", report)
        self.assertNotIn("Tap on Answer", report)

    def test_one_build_alone(self):
        self.assertIn("| Tap on Call until the ring is on its way | 40 ms | later | 255 |\n", self.report("missing", "after"))

    def test_an_offset_before_the_start(self):
        self.assertEqual(speed.change(-20, 30), "+50")
        self.assertEqual(speed.change(None, 30), "")

    def test_nothing_measured(self):
        with tempfile.TemporaryDirectory() as empty, self.assertRaises(SystemExit):
            speed.main([empty])


if __name__ == "__main__":
    unittest.main()
