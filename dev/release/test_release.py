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
        stub.write_text('#!/bin/sh\n[ "$1 $2" = "secret set" ] && cat > "$SECRETS/$3"\nexit 0\n')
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
        self.assertEqual(0o700, (self.folder / "key").stat().st_mode & 0o777)

    def test_an_existing_key_is_never_replaced(self):
        self.assertEqual(0, self.run_setup().returncode)
        before = (self.folder / "key/send-release.jks").read_bytes()
        self.assertNotEqual(0, self.run_setup().returncode)
        self.assertEqual(before, (self.folder / "key/send-release.jks").read_bytes())


if __name__ == "__main__":
    unittest.main()
