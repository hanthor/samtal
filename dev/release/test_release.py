"""Unit tests for the release helpers (stdlib unittest, stub gh, no network).

    python3 -m unittest discover -s dev/release -p 'test_*.py'
"""
import base64
import json
import os
import pathlib
import re
import shutil
import subprocess
import tempfile
import textwrap
import unittest
import urllib.parse

import obtainium

ROOT = pathlib.Path(__file__).resolve().parents[2]


class ObtainiumTest(unittest.TestCase):
    def test_the_readme_has_the_current_link(self):
        self.assertIn(obtainium.link(), (ROOT / "README.md").read_text())

    def test_the_link_carries_the_app(self):
        query = urllib.parse.parse_qs(urllib.parse.urlsplit(obtainium.link()).query)
        self.assertTrue(query["r"][0].startswith("obtainium://app/"))
        app = json.loads(urllib.parse.unquote(query["r"][0].removeprefix("obtainium://app/")))
        self.assertIn(f'applicationId = "{app["id"]}"', (ROOT / "app/build.gradle.kts").read_text())
        self.assertTrue(json.loads(app["additionalSettings"])["includePrereleases"])

    def test_only_signed_apks_for_one_processor_are_offered(self):
        def offered(name):
            return re.search(obtainium.APK_FILTER, name) is not None

        self.assertTrue(offered("Send-0.1.0-rc.19-arm64-v8a.apk"))
        self.assertTrue(offered("Send-1.0.0-x86_64.apk"))
        self.assertFalse(offered("Send-0.1.0-rc.18-UNOFFICIAL-ci-signed-arm64-v8a.apk"))
        self.assertFalse(offered("Send-0.1.0-rc.19-universal.apk"))
        self.assertFalse(offered("Send-0.1.0-rc.19.aab"))
        # The names release.yml gives them.
        self.assertIn('base="Send-$version$suffix"', (ROOT / ".github/workflows/release.yml").read_text())


@unittest.skipUnless(shutil.which("keytool"), "needs a JDK")
class SigningTest(unittest.TestCase):
    def setUp(self):
        self.folder = pathlib.Path(self.enterContext(tempfile.TemporaryDirectory()))
        stub = self.folder / "bin/gh"
        stub.parent.mkdir()
        # Keeps what each secret was set to; no secret is there yet.
        stub.write_text('#!/bin/sh\necho "$*" >> "$SECRETS/../calls"\n[ "$1 $2" = "secret set" ] && cat > "$SECRETS/$3"\nexit 0\n')
        stub.chmod(0o755)
        (self.folder / "secrets").mkdir()
        self.env = {**os.environ, "PATH": f"{stub.parent}:{os.environ['PATH']}", "SECRETS": str(self.folder / "secrets")}

    def run_setup(self):
        return subprocess.run([ROOT / "dev/release/setup-signing.sh", self.folder / "key"], env=self.env, capture_output=True, text=True)

    def test_the_secrets_open_the_key(self):
        done = self.run_setup()
        self.assertEqual(0, done.returncode, done.stderr)
        secret = {name: (self.folder / "secrets" / name).read_text() for name in ("SEND_KEYSTORE_BASE64", "SEND_KEYSTORE_PASSWORD", "SEND_KEY_ALIAS", "SEND_KEY_PASSWORD")}
        self.assertNotIn(secret["SEND_KEYSTORE_PASSWORD"], done.stdout + done.stderr)
        copy = self.folder / "copy.jks"
        copy.write_bytes(base64.b64decode(secret["SEND_KEYSTORE_BASE64"]))
        listed = subprocess.run(["keytool", "-list", "-keystore", copy, "-storepass", secret["SEND_KEYSTORE_PASSWORD"], "-alias", secret["SEND_KEY_ALIAS"]], capture_output=True, text=True)
        self.assertIn("PrivateKeyEntry", listed.stdout)
        # The first signed release starts once every secret is there.
        self.assertTrue((self.folder / "calls").read_text().splitlines()[-1].startswith("workflow run autorelease.yml"))
        self.assertEqual(0o700, (self.folder / "key").stat().st_mode & 0o777)

    def test_an_existing_key_is_never_replaced(self):
        self.assertEqual(0, self.run_setup().returncode)
        before = (self.folder / "key/send-release.jks").read_bytes()
        self.assertNotEqual(0, self.run_setup().returncode)
        self.assertEqual(before, (self.folder / "key/send-release.jks").read_bytes())


class FollowRunTest(unittest.TestCase):
    """dev/release/follow-run.sh against a gh that tells the run's states one after the other."""

    def follow(self, *states, tries=10):
        folder = pathlib.Path(self.enterContext(tempfile.TemporaryDirectory()))
        (folder / "states").write_text("".join(f"{state}\n" for state in states))
        gh = folder / "gh"
        gh.write_text(
            '#!/bin/sh\ncd "$(dirname "$0")"\n'
            'if [ "$2" = rerun ]; then echo "$*" >> reruns; exit 0; fi\n'
            "head -n1 states\n[ \"$(wc -l < states)\" -gt 1 ] && sed -i 1d states\nexit 0\n"
        )
        gh.chmod(0o755)
        env = {**os.environ, "PATH": f"{folder}:{os.environ['PATH']}", "FOLLOW_SECONDS": "0", "FOLLOW_TRIES": str(tries)}
        done = subprocess.run([ROOT / "dev/release/follow-run.sh", "7"], env=env, capture_output=True, text=True)
        reruns = folder / "reruns"
        return done.returncode, reruns.read_text().splitlines() if reruns.exists() else []

    def test_a_run_that_passes_is_left_alone(self):
        self.assertEqual((0, []), self.follow("in_progress  1", "completed success 1"))

    def test_a_failure_gets_one_more_try(self):
        # Right after asking for the second try GitHub may still tell the first one's end.
        states = "completed failure 1", "completed failure 1", "queued  2", "completed success 2"
        self.assertEqual((0, ["run rerun 7 --failed"]), self.follow(*states))

    def test_a_second_failure_is_final(self):
        code, reruns = self.follow("completed failure 1", "completed failure 2")
        self.assertNotEqual(0, code)
        self.assertEqual(1, len(reruns))

    def test_a_run_someone_already_retried_or_cancelled_isnt_tried_again(self):
        for state in ("completed failure 2", "completed cancelled 1"):
            code, reruns = self.follow(state)
            self.assertNotEqual(0, code)
            self.assertEqual([], reruns)

    def test_a_run_that_never_ends_fails(self):
        self.assertNotEqual(0, self.follow("in_progress  1", tries=3)[0])


class NextTagTest(unittest.TestCase):
    """The step of autorelease.yml that chooses the next tag, run as it is there."""

    def next_tag(self, *tags, floor=None, final=False, at="main", green=()):
        folder = pathlib.Path(self.enterContext(tempfile.TemporaryDirectory()))
        git = ["git", "-c", "user.name=t", "-c", "user.email=t@example.org", "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false"]
        subprocess.run(["git", "init", "-q", "--bare", folder / "origin"], check=True)
        subprocess.run(["git", "init", "-q", "-b", "main", folder / "work"], check=True)
        work = folder / "work"
        for tag in (*tags, None):
            subprocess.run([*git, "commit", "-q", "--allow-empty", "-m", "change"], cwd=work, check=True)
            if tag:
                subprocess.run([*git, "tag", "-a", tag, "-m", tag], cwd=work, check=True)
        subprocess.run(["git", "remote", "add", "origin", folder / "origin"], cwd=work, check=True)
        subprocess.run(["git", "push", "-q", "--tags", "origin", "main"], cwd=work, check=True)
        if floor is not None:
            (work / "dev/release").mkdir(parents=True)
            (work / "dev/release/next-at-least").write_text(floor)
        workflow = (ROOT / ".github/workflows/autorelease.yml").read_text()
        subprocess.run(["git", "checkout", "-q", at], cwd=work, check=True)
        script = re.search(r"- name: Choose the next tag\n.*?run: \|\n(.*?)\n      - name:", workflow, re.S)[1]
        # A stand-in for gh: the commits of main whose tests passed, newest first.
        shas = [subprocess.run(["git", "rev-parse", commit], cwd=work, check=True, capture_output=True, text=True).stdout for commit in green]
        (folder / "green").write_text("".join(shas))
        (folder / "gh").write_text(f"#!/bin/sh\ncat '{folder / 'green'}'\n")
        (folder / "gh").chmod(0o755)
        output = folder / "output"
        output.touch()
        path = f"{folder}:{os.environ['PATH']}"
        env = {**os.environ, "PATH": path, "GITHUB_REPOSITORY": "o/r", "GITHUB_OUTPUT": str(output), "GITHUB_EVENT_NAME": "workflow_run", "FINAL": str(final).lower(), "HAS_KEY": "true"}
        done = subprocess.run(["bash", "-c", textwrap.dedent(script)], cwd=work, env=env, capture_output=True, text=True)
        self.tagged = subprocess.run(["git", "rev-parse", "HEAD"], cwd=work, check=True, capture_output=True, text=True).stdout
        self.main = subprocess.run(["git", "rev-parse", "main"], cwd=work, check=True, capture_output=True, text=True).stdout
        told = dict(line.split("=", 1) for line in output.read_text().splitlines())
        return told.get("tag") if done.returncode == 0 else None

    def test_candidates_count_on(self):
        self.assertEqual("v0.1.0-rc.1", self.next_tag())
        self.assertEqual("v0.1.0-rc.10", self.next_tag("v0.1.0-rc.8", "v0.1.0-rc.9"))
        self.assertEqual("v0.1.1-rc.1", self.next_tag("v0.1.0-rc.9", "v0.1.0"))

    def test_after_the_last_candidate_comes_the_next_patch(self):
        self.assertEqual("v0.1.0-rc.98", self.next_tag("v0.1.0-rc.97"))
        self.assertEqual("v0.1.1-rc.1", self.next_tag("v0.1.0-rc.98"))
        self.assertEqual("v0.1.1-rc.2", self.next_tag("v0.1.0-rc.98", "v0.1.1-rc.1"))
        self.assertEqual("v0.2.0-rc.1", self.next_tag("v0.1.99-rc.98"))
        self.assertIsNone(self.next_tag("v0.99.99-rc.98"))

    def test_a_commit_that_is_already_released_is_left_alone(self):
        # The tests of an older commit can end after those of a newer one.
        for at in ("v0.1.0-rc.9", "v0.1.0-rc.9~1"):
            self.assertEqual("", self.next_tag("v0.1.0-rc.7", "v0.1.0-rc.9", at=at))

    def test_the_newest_commit_that_passed_is_released(self):
        # Merges queued up behind a slow release: the first of them to get its turn releases the last.
        self.assertEqual("v0.1.0-rc.8", self.next_tag("v0.1.0-rc.7", at="main~1", green=("main", "main~1")))
        self.assertEqual(self.main, self.tagged)
        # A newer commit without passing tests is not.
        self.next_tag("v0.1.0-rc.7", at="main~1", green=("main~1",))
        self.assertNotEqual(self.main, self.tagged)

    def test_numbers_can_be_skipped(self):
        self.assertEqual("v0.1.0-rc.56", self.next_tag("v0.1.0-rc.50", floor="v0.1.0-rc.56\n"))
        self.assertEqual("v0.1.0-rc.10", self.next_tag("v0.1.0-rc.8", floor="v0.1.0-rc.10\n"))

    def test_a_number_already_passed_changes_nothing(self):
        self.assertEqual("v0.1.0-rc.57", self.next_tag("v0.1.0-rc.56", floor="v0.1.0-rc.56\n"))
        self.assertEqual("v0.1.1-rc.1", self.next_tag("v0.1.0-rc.60", "v0.1.0", floor="v0.1.0-rc.56\n"))
        self.assertEqual("v0.1.0", self.next_tag("v0.1.0-rc.60", floor="v0.1.0-rc.70\n", final=True))

    def test_a_number_that_makes_no_sense_stops_the_release(self):
        for floor in ("v0.1.0-rc.99", "0.1.0-rc.56", "v0.1.0", "v0.1.0-rc.056"):
            self.assertIsNone(self.next_tag("v0.1.0-rc.50", floor=floor))

    def test_the_file_here_is_valid(self):
        self.assertIsNotNone(self.next_tag("v0.1.0-rc.1", floor=(ROOT / "dev/release/next-at-least").read_text()))


class ReportTest(unittest.TestCase):
    """The last step of autorelease.yml, run as it is there with a stand-in for gh."""

    def report(self, *issues, ok):
        folder = pathlib.Path(self.enterContext(tempfile.TemporaryDirectory()))
        gh = folder / "gh"
        gh.write_text('#!/bin/bash\nif [ "$1" = api ]; then printf "%s" "$ISSUES"; else echo "$2 $3" >> "$CALLS"; fi\n')
        gh.chmod(0o755)
        calls = folder / "calls"
        calls.touch()
        workflow = (ROOT / ".github/workflows/autorelease.yml").read_text()
        script = textwrap.dedent(workflow.rsplit("- run: |\n", 1)[1])
        env = {
            **os.environ, "PATH": f"{folder}:{os.environ['PATH']}", "ISSUES": "\n".join(issues), "CALLS": str(calls),
            "OK": str(ok).lower(), "TAG": "v0.1.0-rc.2", "TITLE": "Automatic release failed", "TESTS": "", "THIS": "run", "GH_REPO": "o/r",
        }
        subprocess.run(["bash", "-c", script], env=env, check=True)
        return calls.read_text().splitlines()

    def test_a_release_closes_every_open_report(self):
        self.assertEqual(["close 9", "close 4"], self.report("9", "4", ok=True))
        self.assertEqual([], self.report(ok=True))

    def test_a_failure_goes_to_the_open_report(self):
        self.assertEqual(["comment 9"], self.report("9", "4", ok=False))
        self.assertEqual(["create --title"], self.report(ok=False))


if __name__ == "__main__":
    unittest.main()
