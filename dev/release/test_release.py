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


if __name__ == "__main__":
    unittest.main()
