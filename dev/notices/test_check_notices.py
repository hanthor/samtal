"""Unit tests for dev/check-notices.sh (stdlib unittest, no Gradle, no network, no real APK).

    python3 -m unittest discover -s dev/notices -p 'test_*.py'

The script locates coverage.txt, THIRD_PARTY_NOTICES.txt and the license texts relative to its own
path, so each test copies it into a throwaway tree and writes small fixtures there. `unzip` is
replaced by a stub that lists the lines of a text file standing in for an APK.
"""
import os
import pathlib
import shutil
import stat
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parent.parent / "check-notices.sh"

NOTICES = """Preamble paragraph.

Kotlin standard library
License: Apache-2.0

AndroidX libraries
License: Apache-2.0

Java Native Access (JNA)
License: Apache-2.0 OR LGPL-2.1-or-later
"""

COVERAGE = """# comment line
org.jetbrains.kotlin = Kotlin standard library   # trailing comment
org.jetbrains:annotations = Kotlin standard library
androidx.* = AndroidX libraries
net.java.dev.jna:jna = Java Native Access (JNA)
libjnidispatch.so = Java Native Access (JNA)
"""

DEPS = """releaseRuntimeClasspath - Runtime classpath of compilation 'release'.
+--- org.jetbrains.kotlin:kotlin-stdlib:2.0.0
|    \\--- org.jetbrains:annotations:13.0
+--- androidx.compose.ui:ui:1.6.0 -> 1.7.0 (*)
+--- androidx.core:core-ktx -> 1.13.1
+--- net.java.dev.jna:jna:{strictly 5.14.0} -> 5.14.0
|    \\--- org.jetbrains.kotlin:kotlin-stdlib:2.0.0 (*)
+--- project :other
\\--- androidx.annotation:annotation:1.8.0 (c)
"""


class CheckNoticesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = pathlib.Path(tmp.name)
        (self.root / "dev" / "notices").mkdir(parents=True)
        shutil.copy(SCRIPT, self.root / "dev" / "check-notices.sh")
        self.assets = self.root / "app" / "src" / "main" / "assets"
        (self.assets / "licenses").mkdir(parents=True)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        stub = self.bin / "unzip"
        stub.write_text(
            "#!/usr/bin/env bash\n"
            '# usage: unzip -Z1 <apk> \'lib/*\' ; the "apk" is a text file with one entry per line\n'
            '[ -f "$2" ] || exit 9\n'
            "grep -E '^lib/' \"$2\"\n"
        )
        stub.chmod(stub.stat().st_mode | stat.S_IXUSR)
        self.write("dev/notices/coverage.txt", COVERAGE)
        self.write("app/src/main/assets/THIRD_PARTY_NOTICES.txt", NOTICES)
        self.write("app/src/main/assets/licenses/Apache-2.0.txt", "Apache text\n")
        self.write("app/src/main/assets/licenses/LGPL-2.1-or-later.txt", "LGPL text\n")

    def write(self, rel, text):
        path = self.root / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        return str(path)

    def run_script(self, *args):
        env = dict(os.environ, PATH=f"{self.bin}{os.pathsep}{os.environ['PATH']}")
        return subprocess.run(
            ["bash", str(self.root / "dev" / "check-notices.sh"), *args],
            cwd=self.root,
            env=env,
            capture_output=True,
            text=True,
        )

    def check_deps(self, deps=DEPS):
        return self.run_script("--deps", self.write("deps.txt", deps))

    def check_apk(self, *entries):
        return self.run_script("--apk", self.write("app.apk", "".join(f"{e}\n" for e in entries)))

    # usage

    def test_no_arguments_is_a_usage_error(self):
        result = self.run_script()
        self.assertEqual(result.returncode, 2)
        self.assertIn("usage:", result.stderr)

    def test_unknown_argument_is_a_usage_error(self):
        result = self.run_script("--bogus")
        self.assertEqual(result.returncode, 2)
        self.assertIn("usage:", result.stderr)

    # --deps

    def test_covered_dependencies_pass_and_resolved_list_is_deduplicated(self):
        result = self.check_deps()
        self.assertEqual(result.returncode, 0, result.stdout)
        lines = result.stdout.splitlines()
        self.assertIn("Resolved release runtime dependencies (5):", lines)
        for expected in (
            "org.jetbrains.kotlin:kotlin-stdlib:2.0.0",
            "org.jetbrains:annotations:13.0",
            "androidx.compose.ui:ui:1.7.0",
            "androidx.core:core-ktx:1.13.1",
            "net.java.dev.jna:jna:5.14.0",
        ):
            self.assertIn(expected, lines)
        self.assertIn(
            "THIRD_PARTY_NOTICES.txt covers every checked dependency and native library.", lines
        )

    def test_constraint_and_project_lines_are_not_dependencies(self):
        result = self.check_deps()
        self.assertNotIn("androidx.annotation:annotation", result.stdout)
        self.assertNotIn("project", result.stdout)

    def test_unmapped_dependency_fails(self):
        result = self.check_deps(DEPS + "+--- com.example:extra:1.0\n")
        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::com.example:extra:1.0 is bundled but not covered", result.stdout)
        self.assertIn("Update app/src/main/assets/THIRD_PARTY_NOTICES.txt", result.stdout)

    def test_group_selector_does_not_cover_a_different_group_with_the_same_prefix(self):
        result = self.check_deps("+--- org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0\n")
        self.assertEqual(result.returncode, 1)
        self.assertIn("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0 is bundled but not covered", result.stdout)

    def test_group_wildcard_covers_the_group_itself_and_subgroups(self):
        result = self.check_deps("+--- androidx:thing:1.0\n+--- androidx.a.b:c:1.0\n")
        self.assertEqual(result.returncode, 1)  # only the other selectors are stale
        self.assertNotIn("androidx:thing:1.0 is bundled", result.stdout)
        self.assertNotIn("androidx.a.b:c:1.0 is bundled", result.stdout)

    def test_stale_mapping_fails(self):
        result = self.check_deps("+--- org.jetbrains.kotlin:kotlin-stdlib:2.0.0\n+--- androidx.core:core-ktx:1.0\n")
        self.assertEqual(result.returncode, 1)
        self.assertIn("coverage.txt entry 'net.java.dev.jna:jna' matches no resolved dependency (stale?)", result.stdout)

    def test_exact_artifact_selector_wins_over_group_selector(self):
        self.write(
            "dev/notices/coverage.txt",
            COVERAGE + "net.java.dev.jna = Kotlin standard library\n",
        )
        result = self.check_deps()
        # jna resolves through the exact entry, so the group entry matches nothing and is stale
        self.assertEqual(result.returncode, 1)
        self.assertIn("coverage.txt entry 'net.java.dev.jna' matches no resolved dependency (stale?)", result.stdout)
        self.assertNotIn("entry 'net.java.dev.jna:jna' matches no", result.stdout)

    def test_mapping_to_a_missing_heading_fails(self):
        self.write("dev/notices/coverage.txt", COVERAGE + "org.example = Not a heading\n")
        result = self.check_deps()
        self.assertEqual(result.returncode, 1)
        self.assertIn(
            "::error::coverage.txt maps to 'Not a heading', which is not a heading in THIRD_PARTY_NOTICES.txt",
            result.stdout,
        )

    def test_unresolved_dependencies_fail_immediately(self):
        result = self.check_deps(DEPS + "+--- com.example:missing:1.0 FAILED\n")
        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::Unresolved dependencies in", result.stdout)
        self.assertIn("com.example:missing:1.0 FAILED", result.stdout)
        self.assertNotIn("Resolved release runtime dependencies", result.stdout)

    def test_empty_dependency_report_fails(self):
        result = self.check_deps("releaseRuntimeClasspath - nothing here\n")
        # The script has an "::error::No dependencies found" branch, but under `set -eo pipefail` the empty
        # `grep -v` pipeline aborts the assignment first, so today it exits 1 without printing a message.
        self.assertEqual(result.returncode, 1)
        self.assertNotIn("covers every checked dependency", result.stdout)
        self.assertNotIn("Resolved release runtime dependencies", result.stdout)

    def test_version_stated_in_notices_must_match_resolved_version(self):
        self.write(
            "app/src/main/assets/THIRD_PARTY_NOTICES.txt",
            NOTICES.replace(
                "Java Native Access (JNA)\n",
                "Java Native Access (JNA)\nArtifact: net.java.dev.jna:jna:5.13.0\n",
            ),
        )
        result = self.check_deps()
        self.assertEqual(result.returncode, 1)
        self.assertIn(
            "::error::THIRD_PARTY_NOTICES.txt names net.java.dev.jna:jna:5.13.0 but the release build resolves "
            "net.java.dev.jna:jna:5.14.0",
            result.stdout,
        )

    def test_version_stated_in_notices_that_matches_passes(self):
        self.write(
            "app/src/main/assets/THIRD_PARTY_NOTICES.txt",
            NOTICES.replace(
                "Java Native Access (JNA)\n",
                "Java Native Access (JNA)\nArtifact: net.java.dev.jna:jna:5.14.0\n",
            ),
        )
        self.assertEqual(self.check_deps().returncode, 0)

    # license texts

    def test_named_license_without_a_text_file_fails(self):
        (self.assets / "licenses" / "LGPL-2.1-or-later.txt").unlink()
        result = self.check_deps()
        self.assertEqual(result.returncode, 1)
        self.assertIn(
            "::error::THIRD_PARTY_NOTICES.txt names license 'LGPL-2.1-or-later' but "
            "app/src/main/assets/licenses/LGPL-2.1-or-later.txt is missing",
            result.stdout,
        )

    def test_empty_license_file_counts_as_missing(self):
        self.write("app/src/main/assets/licenses/Apache-2.0.txt", "")
        result = self.check_deps()
        self.assertEqual(result.returncode, 1)
        self.assertIn("names license 'Apache-2.0' but", result.stdout)

    def test_agpl_uses_assets_license_and_licenseref_is_skipped(self):
        self.write(
            "app/src/main/assets/THIRD_PARTY_NOTICES.txt",
            NOTICES + "\nSomething\nLicense: AGPL-3.0-only (upstream: AGPL-3.0-only OR LicenseRef-X)\n"
            "- MIT OR LicenseRef-Y: some-crate\n",
        )
        self.write("app/src/main/assets/licenses/MIT.txt", "MIT text\n")
        result = self.check_deps()
        self.assertEqual(result.returncode, 1)
        self.assertIn("app/src/main/assets/LICENSE.txt is missing", result.stdout)
        self.assertNotIn("LicenseRef", result.stdout)
        self.assertNotIn("licenses/MIT.txt is missing", result.stdout)
        self.write("app/src/main/assets/LICENSE.txt", "AGPL text\n")
        self.assertEqual(self.check_deps().returncode, 0)

    def test_crate_style_license_line_needs_each_spdx_id(self):
        self.write(
            "app/src/main/assets/THIRD_PARTY_NOTICES.txt",
            NOTICES + "\nRust crates\n- (MIT OR Zlib) AND ISC: foo, bar\n",
        )
        result = self.check_deps()
        self.assertEqual(result.returncode, 1)
        for lic in ("MIT", "Zlib", "ISC"):
            self.assertIn(f"names license '{lic}'", result.stdout)

    # --apk

    def test_native_libraries_are_listed_by_file_name_and_covered_ones_pass(self):
        result = self.check_apk(
            "classes.dex", "lib/arm64-v8a/libjnidispatch.so", "lib/x86_64/libjnidispatch.so"
        )
        self.assertEqual(result.returncode, 0, result.stdout)
        self.assertEqual(result.stdout.count("libjnidispatch.so\n"), 1)  # one entry per file name, not per ABI
        self.assertIn("covers every checked dependency and native library.", result.stdout)

    def test_unmapped_native_library_fails(self):
        result = self.check_apk("lib/arm64-v8a/libjnidispatch.so", "lib/arm64-v8a/libsurprise.so")
        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::libsurprise.so is bundled but not covered", result.stdout)

    def test_stale_native_library_mapping_fails(self):
        result = self.check_apk("lib/arm64-v8a/libother.so")
        self.assertEqual(result.returncode, 1)
        self.assertIn("coverage.txt entry 'libjnidispatch.so' matches no bundled native library (stale?)", result.stdout)

    def test_apk_without_native_libraries_reports_none(self):
        result = self.check_apk("classes.dex")
        self.assertIn("(none)", result.stdout)
        self.assertIn("coverage.txt entry 'libjnidispatch.so' matches no bundled native library", result.stdout)

    def test_deps_and_apk_can_be_combined(self):
        deps = self.write("deps.txt", DEPS)
        apk = self.write("a.apk", "lib/arm64-v8a/libjnidispatch.so\n")
        result = self.run_script("--deps", deps, "--apk", apk)
        self.assertEqual(result.returncode, 0, result.stdout)
        self.assertIn("Resolved release runtime dependencies", result.stdout)
        self.assertIn("Native libraries in", result.stdout)


if __name__ == "__main__":
    unittest.main()
