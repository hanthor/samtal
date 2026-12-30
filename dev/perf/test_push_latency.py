import unittest

import push_latency as perf

# The layout `adb logcat -b main,events -v epoch` prints; every value is made up.
LOG = """--------- beginning of events
     1000.000  1500  1600 I am_proc_start: [0,4000,10001,com.example.other,broadcast,{com.example.other/.R}]
     1001.000  1500  1600 I am_proc_start: [0,4242,10002,io.github.hanthor.samtal,broadcast,{io.github.hanthor.samtal/.R}]
     1001.400  4242  4242 I SendApplication: 10WH bootstrap: totalMs=300 rustMs=200
     1001.500  4000  4000 I SamtalPerf: session open
     1001.600  4242  4260 I SamtalPerf: push received
     1002.600  4242  4260 I SamtalPerf: session open
     1005.000  4242  4260 I SamtalPerf: event read
     1005.100  1500  1700 I notification_enqueue: [10002,4242,io.github.hanthor.samtal,7,NULL,0,Notification(channel=reminders),0]
     1007.250  1500  1700 I notification_enqueue: [10002,4242,io.github.hanthor.samtal,8,room,0,Notification(channel=messages shortcut=a),0]
"""


class ParseTest(unittest.TestCase):
    def test_takes_each_stage_from_this_apps_process(self):
        seen = perf.parse(LOG)
        self.assertEqual(
            {"woken": 1001.0, "app": 1001.4, "push": 1001.6, "session": 1002.6, "event": 1005.0, "notified": 1007.25},
            seen,
        )

    def test_leaves_out_what_was_logged_before_the_send(self):
        self.assertEqual({}, perf.parse(LOG, since=1008.0))

    def test_durations_run_from_the_stage_before(self):
        seen = dict(perf.parse(LOG), sent=1000.5)
        times = perf.durations(seen, start=1000.0)
        self.assertEqual(500, times["sent"])
        self.assertEqual(500, times["woken"])
        self.assertEqual(2400, times["event"])
        self.assertEqual(7250, times["total"])
        self.assertEqual(6250, times["wake_to_notified"])

    def test_a_missing_stage_is_left_out(self):
        times = perf.durations({"woken": 2.0, "notified": 5.0}, start=1.0)
        self.assertEqual({"woken": 1000, "notified": 3000, "total": 4000, "wake_to_notified": 3000}, times)


class TableTest(unittest.TestCase):
    def test_medians_and_worst_side_by_side(self):
        text = perf.table([("before", [{"total": 10}, {"total": 30}, {"total": 20}]), ("after", [{"total": 5}, {}])])
        self.assertIn("| **send → notification** | 20 | 30 | 5 (1/2) | 5 |", text)


if __name__ == "__main__":
    unittest.main()
