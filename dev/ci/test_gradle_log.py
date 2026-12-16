"""Unit tests for gradle-log.sh (stdlib unittest, stub ./gradlew, no Gradle, no network).

    python3 -m unittest discover -s dev/ci -p 'test_*.py'
"""
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).with_name("gradle-log.sh")

# Stub wrapper: prints its arguments one per line (stdout), a diagnostic on stderr, and exits with
# $STUB_EXIT, so a test can tell what Gradle received and which stream the log captured.
STUB_GRADLEW = """#!/usr/bin/env bash
for arg in "$@"; do printf 'arg=%s\\n' "$arg"; done
echo "e: file:///x/Foo.kt:1:1 boom" >&2
exit "${STUB_EXIT:-0}"
"""


class GradleLogTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.cwd = pathlib.Path(tmp.name)
        gradlew = self.cwd / "gradlew"
        gradlew.write_text(STUB_GRADLEW)
        gradlew.chmod(0o755)

    def run_script(self, *args, exit_code=0):
        env = dict(os.environ, STUB_EXIT=str(exit_code))
        return subprocess.run(
            ["bash", str(SCRIPT), *args], cwd=self.cwd, env=env, capture_output=True, text=True
        )

    def test_success_exit_status_and_log_copy(self):
        log = self.cwd / "build.log"
        result = self.run_script(str(log), ":app:assembleDebug")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("arg=:app:assembleDebug", result.stdout)
        self.assertIn("arg=:app:assembleDebug", log.read_text())

    def test_gradle_failure_status_survives_the_tee_pipe(self):
        log = self.cwd / "build.log"
        result = self.run_script(str(log), ":app:testDebugUnitTest", exit_code=3)
        self.assertEqual(result.returncode, 3)
        self.assertIn("arg=:app:testDebugUnitTest", log.read_text())

    def test_stderr_is_captured_in_the_log_and_shown_on_stdout(self):
        log = self.cwd / "build.log"
        result = self.run_script(str(log), "build")
        line = "e: file:///x/Foo.kt:1:1 boom"
        self.assertIn(line, log.read_text())
        self.assertIn(line, result.stdout)

    def test_log_directory_is_created(self):
        log = self.cwd / "nested" / "deeper" / "build.log"
        result = self.run_script(str(log), "build")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(log.exists())

    def test_first_argument_is_the_log_and_the_rest_go_to_gradle_verbatim(self):
        log = self.cwd / "build.log"
        self.run_script(str(log), "--no-daemon", "-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g", ":app:lintDebug")
        args = [l for l in log.read_text().splitlines() if l.startswith("arg=")]
        self.assertEqual(
            args,
            [
                "arg=--no-daemon",
                "arg=-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g",
                "arg=:app:lintDebug",
            ],
        )

    def test_log_is_overwritten_not_appended(self):
        log = self.cwd / "build.log"
        log.write_text("stale line from a previous run\n")
        self.run_script(str(log), "build")
        self.assertNotIn("stale", log.read_text())


if __name__ == "__main__":
    unittest.main()
