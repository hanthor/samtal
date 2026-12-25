"""Unit tests for native-crates.py (stdlib unittest, no network, no `strings` binary).

    python3 -m unittest discover -s dev/notices -p 'test_*.py'
"""
import importlib.util
import io
import json
import pathlib
import subprocess
import sys
import unittest
from contextlib import redirect_stdout
from unittest import mock

SCRIPT = pathlib.Path(__file__).with_name("native-crates.py")
_spec = importlib.util.spec_from_file_location("native_crates", SCRIPT)
nc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(nc)


def run_main(binary_strings: bytes, licenses: dict, argv=("native-crates.py", "lib.so")) -> str:
    """Runs main() against fake `strings` output; `licenses` maps crates.io path to the JSON it returns."""
    requested = []

    def fake_crates_io(path):
        requested.append(path)
        return licenses.get(path, {})

    completed = subprocess.CompletedProcess(args=[], returncode=0, stdout=binary_strings)
    out = io.StringIO()
    with mock.patch.object(sys, "argv", list(argv)), \
            mock.patch.object(nc.subprocess, "run", return_value=completed) as run, \
            mock.patch.object(nc, "crates_io", side_effect=fake_crates_io), \
            mock.patch.object(nc.time, "sleep"), \
            redirect_stdout(out):
        nc.main()
    run.assert_called_once_with(["strings", "-n", "6", argv[1]], check=True, capture_output=True)
    run_main.requested = requested
    return out.getvalue()


class SpdxTest(unittest.TestCase):
    def test_slash_becomes_or(self):
        self.assertEqual(nc.spdx("MIT/Apache-2.0"), "MIT OR Apache-2.0")

    def test_slash_with_spaces_and_padding(self):
        self.assertEqual(nc.spdx("  MIT / Apache-2.0 \n"), "MIT OR Apache-2.0")

    def test_expression_without_slash_is_only_stripped(self):
        self.assertEqual(nc.spdx(" Apache-2.0 WITH LLVM-exception "), "Apache-2.0 WITH LLVM-exception")


class PatternTest(unittest.TestCase):
    def test_registry_extracts_crate_directory(self):
        m = nc.REGISTRY.search(b"/home/u/.cargo/registry/src/index.crates.io-6f17d22bba15001f/tokio-1.40.0/src/lib.rs")
        self.assertEqual(m.group(1), b"tokio-1.40.0")

    def test_registry_needs_a_trailing_slash(self):
        self.assertIsNone(nc.REGISTRY.search(b"registry/src/index.crates.io-abc/tokio-1.40.0"))

    def test_versioned_splits_name_and_version(self):
        self.assertEqual(nc.VERSIONED.match("serde_json-1.0.120").groups(), ("serde_json", "1.0.120"))

    def test_versioned_keeps_prerelease_and_build_metadata(self):
        self.assertEqual(nc.VERSIONED.match("foo-2.0.0-rc.1+build.5").groups(), ("foo", "2.0.0-rc.1+build.5"))

    def test_versioned_splits_on_the_last_version_in_hyphenated_names(self):
        self.assertEqual(nc.VERSIONED.match("aws-lc-sys-0.21.2").groups(), ("aws-lc-sys", "0.21.2"))

    def test_versioned_rejects_directory_without_version(self):
        self.assertIsNone(nc.VERSIONED.match("src"))

    def test_git_checkout_dir(self):
        m = nc.GIT.search(b"/root/.cargo/git/checkouts/zxcvbn-rs-0123456789abcdef/abc1234/src/lib.rs")
        self.assertEqual(m.group(1), b"zxcvbn-rs-0123456789abcdef")
        self.assertEqual(nc.GIT_DIR.match(m.group(1).decode()).group(1), "zxcvbn-rs")

    def test_git_dir_needs_sixteen_hex_digits(self):
        self.assertIsNone(nc.GIT_DIR.match("zxcvbn-rs-0123"))


class MainTest(unittest.TestCase):
    REG = b"/h/.cargo/registry/src/index.crates.io-6f17d22bba15001f/%s/src/lib.rs\n"

    def info(self, license_):
        return {"version": {"license": license_}}

    def test_groups_by_license_largest_group_first(self):
        data = self.REG % b"aaa-1.0.0" + self.REG % b"bbb-2.0.0" + self.REG % b"ccc-3.0.0"
        out = run_main(data, {
            "aaa/1.0.0": self.info("MIT"),
            "bbb/2.0.0": self.info("Apache-2.0"),
            "ccc/3.0.0": self.info("MIT"),
        })
        self.assertEqual(out, "- MIT: aaa 1.0.0, ccc 3.0.0.\n- Apache-2.0: bbb 2.0.0.\n")

    def test_equal_sized_groups_sort_by_license_name(self):
        data = self.REG % b"aaa-1.0.0" + self.REG % b"bbb-2.0.0"
        out = run_main(data, {"aaa/1.0.0": self.info("MIT"), "bbb/2.0.0": self.info("Apache-2.0")})
        self.assertEqual(out, "- Apache-2.0: bbb 2.0.0.\n- MIT: aaa 1.0.0.\n")

    def test_duplicate_paths_list_a_crate_once_and_look_it_up_once(self):
        data = self.REG % b"aaa-1.0.0" * 3
        out = run_main(data, {"aaa/1.0.0": self.info("MIT")})
        self.assertEqual(out, "- MIT: aaa 1.0.0.\n")
        self.assertEqual(run_main.requested, ["aaa/1.0.0"])

    def test_old_slash_license_is_normalised(self):
        out = run_main(self.REG % b"aaa-1.0.0", {"aaa/1.0.0": self.info("MIT/Apache-2.0")})
        self.assertEqual(out, "- MIT OR Apache-2.0: aaa 1.0.0.\n")

    def test_failed_lookup_is_reported_as_unknown(self):
        out = run_main(self.REG % b"aaa-1.0.0", {})
        self.assertEqual(out, "- UNKNOWN: aaa 1.0.0.\n")

    def test_null_license_is_reported_as_unknown(self):
        out = run_main(self.REG % b"aaa-1.0.0", {"aaa/1.0.0": self.info(None)})
        self.assertEqual(out, "- UNKNOWN: aaa 1.0.0.\n")

    def test_git_crate_uses_newest_version_license_and_is_marked_git(self):
        data = b"/r/.cargo/git/checkouts/some-crate-0123456789abcdef/deadbee/src/lib.rs\n"
        out = run_main(data, {"some-crate": {"versions": [{"license": "MPL-2.0"}, {"license": "MIT"}]}})
        self.assertEqual(out, "- MPL-2.0: some-crate (git).\n")
        self.assertEqual(run_main.requested, ["some-crate"])

    def test_git_crate_alias_is_applied(self):
        data = b"/r/.cargo/git/checkouts/zxcvbn-rs-0123456789abcdef/deadbee/src/lib.rs\n"
        out = run_main(data, {"zxcvbn": {"versions": [{"license": "MIT"}]}})
        self.assertEqual(out, "- MIT: zxcvbn (git).\n")
        self.assertEqual(run_main.requested, ["zxcvbn"])

    def test_git_crate_with_no_versions_is_unknown(self):
        data = b"/r/.cargo/git/checkouts/some-crate-0123456789abcdef/deadbee/src/lib.rs\n"
        out = run_main(data, {"some-crate": {"versions": []}})
        self.assertEqual(out, "- UNKNOWN: some-crate (git).\n")

    def test_registry_directory_without_version_is_skipped(self):
        out = run_main(b"/h/.cargo/registry/src/index.crates.io-6f17d22bba15001f/notacrate/src/lib.rs\n", {})
        self.assertEqual(out, "")
        self.assertEqual(run_main.requested, [])

    def test_recognised_c_libraries_are_appended_in_table_order(self):
        data = b"Java_livekit_org_webrtc_Foo\nSQLite format 3\n/x/aws-lc/crypto/y.c\n"
        out = run_main(data, {})
        lines = out.splitlines()
        self.assertEqual(len(lines), 3)
        self.assertTrue(lines[0].startswith("- ISC AND (Apache-2.0 OR ISC) AND OpenSSL: AWS-LC"))
        self.assertTrue(lines[1].startswith("- blessing: SQLite"))
        self.assertTrue(lines[2].startswith("- BSD-3-Clause: libwebrtc"))

    def test_unrelated_binary_prints_nothing(self):
        self.assertEqual(run_main(b"just some strings\n", {}), "")

    def test_waits_after_every_lookup(self):
        data = self.REG % b"aaa-1.0.0" + self.REG % b"bbb-2.0.0"
        completed = subprocess.CompletedProcess(args=[], returncode=0, stdout=data)
        with mock.patch.object(sys, "argv", ["native-crates.py", "lib.so"]), \
                mock.patch.object(nc.subprocess, "run", return_value=completed), \
                mock.patch.object(nc, "crates_io", return_value={}), \
                mock.patch.object(nc.time, "sleep") as sleep, \
                redirect_stdout(io.StringIO()):
            nc.main()
        self.assertEqual(sleep.call_args_list, [mock.call(1), mock.call(1)])

    def test_wrong_argument_count_exits_with_usage(self):
        for argv in (["native-crates.py"], ["native-crates.py", "a", "b"]):
            with self.subTest(argv=argv), mock.patch.object(sys, "argv", argv):
                with self.assertRaises(SystemExit) as raised:
                    nc.main()
                self.assertEqual(raised.exception.code, nc.__doc__)

    def test_strings_failure_propagates(self):
        with mock.patch.object(sys, "argv", ["native-crates.py", "lib.so"]), \
                mock.patch.object(nc.subprocess, "run", side_effect=subprocess.CalledProcessError(1, "strings")):
            with self.assertRaises(subprocess.CalledProcessError):
                nc.main()


class CratesIoTest(unittest.TestCase):
    def response(self, payload):
        cm = mock.MagicMock()
        cm.__enter__.return_value = io.BytesIO(json.dumps(payload).encode())
        return cm

    def test_returns_parsed_json_and_identifies_the_client(self):
        with mock.patch.object(nc.urllib.request, "urlopen", return_value=self.response({"ok": 1})) as urlopen:
            self.assertEqual(nc.crates_io("tokio/1.40.0"), {"ok": 1})
        request = urlopen.call_args.args[0]
        self.assertEqual(request.full_url, "https://crates.io/api/v1/crates/tokio/1.40.0")
        self.assertIn("samtal", request.get_header("User-agent"))

    def test_retries_then_succeeds(self):
        with mock.patch.object(nc.urllib.request, "urlopen", side_effect=[OSError("boom"), self.response({"ok": 2})]) as urlopen, \
                mock.patch.object(nc.time, "sleep") as sleep:
            self.assertEqual(nc.crates_io("x"), {"ok": 2})
        self.assertEqual(urlopen.call_count, 2)
        sleep.assert_called_once_with(2)

    def test_gives_up_after_five_attempts_with_growing_backoff(self):
        with mock.patch.object(nc.urllib.request, "urlopen", side_effect=OSError("down")) as urlopen, \
                mock.patch.object(nc.time, "sleep") as sleep:
            self.assertEqual(nc.crates_io("x"), {})
        self.assertEqual(urlopen.call_count, 5)
        self.assertEqual([c.args[0] for c in sleep.call_args_list], [2, 5, 8, 11, 14])


if __name__ == "__main__":
    unittest.main()
