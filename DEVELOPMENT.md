# Local development

## Building and testing locally

CI (`.github/workflows/android.yml`) is the reference build; a local build needs
the same toolchain:

- JDK 21 (CI uses Temurin). The app compiles for Java 17 and builds with JDK 17 as well, but the unit tests that
  simulate Android 16 need 21.
- An Android SDK with platform `android-37.2`, build-tools `37.0.0` and NDK
  `29.0.14206865`. The NDK only provides `llvm-strip` (`android.ndkVersion`), so
  the version must match. Point Gradle at the SDK with `ANDROID_HOME` or an
  `sdk.dir` line in `local.properties` (git-ignored). With the SDK's
  command-line tools installed, CI installs the packages with:

  ```sh
  sdkmanager 'platforms;android-37.2' 'build-tools;37.0.0' 'ndk;29.0.14206865'
  ```

- Network access to Maven Central, Google's Maven repository and GitHub
  Releases (`settings.gradle.kts` resolves the Element Call and RTC artifacts
  from `element-hq` release downloads).

The device needs Android 14 (API 34) or newer (`minSdk = 34`). From the
repository root, the steps CI runs before the emulator tests are:

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The unit tests include `ScreenUiTest`, which runs Send's own screens on the JVM with
Robolectric, so most design work needs no emulator. To look at what it draws:

```sh
./gradlew :app:testDebugUnitTest --tests '*ScreenUiTest' -PsendScreenshots=/tmp/send-screens
```

Menus and dialogs are separate windows and aren't in those pictures, and screens that
load native libraries (the Matrix SDK, some Material animations) only run on the emulator.

The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. The instrumentation
suite (`./gradlew :app:connectedDebugAndroidTest`) needs a running emulator or
device (CI uses an API 35 x86_64 emulator) and the local Synapse backend from the
next section. Release builds are signed in CI only; see "Releases".

The rules every Samtal client shares (Matrix, Beeper, bridges, notifications) are in [`spec/`](spec/README.md);
`SpecTest` runs its vectors with the other unit tests.

## Local Matrix homeserver

The optional Synapse service provides a disposable backend for account sign-in, encrypted direct-room creation, and message/reaction testing. It binds to the workstation loopback only; do not expose it to a public network.

```sh
sudo ip addr add 10.0.2.2/32 dev lo   # once per boot, for MatrixRTC (below)
docker compose -f dev/matrix/compose.yaml run --rm synapse generate
docker compose -f dev/matrix/compose.yaml up -d
curl --fail http://127.0.0.1:8008/_matrix/client/versions
dev/matrix/seed-demo.sh
dev/matrix/check-rtc.sh
dev/matrix/start-caller.sh                # for ZZCallsWithElementIntegrationTest only
```

This creates `@alice:send.test`, `@bob:send.test` and `@carol:send.test` (only
ever invited, by the details test), `@dana:send.test` and `@erin:send.test`
(only for the identity reset test, which replaces their keys),
`@frank:send.test` and `@grace:send.test` (only for the browser calls) with password
`local-dev-password` and sets Bob's display name. It also raises Synapse's
login and message rate limits on this disposable server (and restarts it once),
because the emulator tests sign in several devices within seconds. Sign into
Alice in Send, create a new encrypted conversation with `@bob:send.test`, then
send a message. The Android SDK creates the room encryption state and encrypts
messages; the fixture never injects plaintext events into encrypted rooms.

### MatrixRTC

The same compose file runs the call backend Element Call needs:

- Synapse advertises the LiveKit transport through MSC4143
  (`experimental_features.msc4143_enabled`, `matrix_rtc.transports` →
  `http://10.0.2.2:8090`) and has MSC4140 delayed events
  (`max_event_delay_duration`), both appended by `seed-demo.sh`.
- `lk-jwt-service` (port 8090) swaps a user's Matrix OpenID token for a
  LiveKit token and creates the LiveKit room; it checks the token at
  `https://send.test:8448/_matrix/federation/v1/openid/userinfo`, which the
  `federation` Caddy service serves for Synapse with a throwaway certificate.
- `livekit` is the SFU (signalling on 7880, media on TCP 7881 and UDP
  50100–50200). `enable_loopback_candidate` makes it listen on the host's
  loopback too, where the emulator's traffic for `10.0.2.2` arrives; without it
  calls join but their media never connects.

The URLs handed to clients name `10.0.2.2`, which is how the Android emulator
reaches the host. The host must answer on that address too, because
lk-jwt-service calls LiveKit's API at the same URL it gives clients: add it to
the loopback interface as above (CI does the same). `check-rtc.sh` walks the
chain once with Alice's account and prints the backend logs if a link is broken.

GitHub Actions provisions this disposable backend and runs the same real app
flow on an Android emulator, including calls between the app and an SDK
client (`ZZRtcCallsIntegrationTest`, `ZZCallsFromTheSystemIntegrationTest`).

`ZZCallsWithElementIntegrationTest` calls with somebody who really talks:
`element-call` (port 8091) is Element's own web app, and `start-caller.sh` opens
it in headless Chrome as Frank, on a device it verifies first (Send takes no
media keys from an unverified one), with Chrome's made-up microphone (a beep each
second) and camera (a moving picture). The tests steer that browser over HTTP on
port 8092 (`caller/caller.mjs` lists the commands) and check both ends: Send
plays his beeps and draws his camera, and the browser decodes Send's test tone
and camera. Undecryptable sound or video never gets that far, so this covers the
encryption as well. Before the emulator starts, the script holds a call between
two browsers, so a broken backend shows up there and not in Send's tests. It
needs Node and Chrome, or another Chromium named in `CHROME`.

How fast calls ring and connect is measured by `dev/calls/speed.sh`, which runs
`ZZCallSpeedTest` with the backend moved away from the emulator
(`dev/calls/network.sh`: 40 and 120 ms there and back). The "Call speed"
workflow does so for every pull request that touches calls, against the branch
it goes to, and puts the comparison in its summary. On a phone, any build tells
the steps of each call and ring: `adb logcat -s SendCallTiming`. After
`adb shell setprop log.tag.SendCallTiming DEBUG` and a restart of Send,
Element Call's core also tells how it connects to the media server
(`dev/calls/connecting.sh` picks both out of a log). With the same setting, a
push that finds Send closed also times a connection of its own to the homeserver
(`probe: dns`, `tcp`, `tls`, `first response`), naming neither server nor room.
It runs beside the ring read, so its name lookup may spare that one its own.
Two phones plugged into a computer compare Send with Element X, Signal, WhatsApp
and others, on several networks and servers: [dev/calls/README.md](dev/calls/README.md).

Sharing into Send can be tried without another app:
`adb shell am start -n io.github.hanthor.samtal/dev.send.matrix.ShareActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "Hello"`.
Conversations appear as direct-share targets in the system share sheet once
their shortcut exists (after a message notification, or after sending there).

**Send's copy of the RTC core.** CI and releases build the native half of the RTC core with Send's changes
([dev/rtc-core](dev/rtc-core/README.md)), which connect to the media server while the phone still rings. A build
without it, such as a plain `./gradlew assembleDebug`, connects after Answer; `dev/rtc-core/build.sh <abi>` makes one
with it.

## Baseline profile

`app/src/main/baselineProfiles/baseline-prof.txt` (and `startup-prof.txt`, which drives DEX layout) is the
list of classes and methods ART compiles ahead of time, so a cold start does not interpret or JIT the startup
path on every install and update. AGP merges it with the libraries' profiles and R8 rewrites it for the
release build; ProfileInstaller installs it on sideloaded builds, where no store does.

It is recorded, not written by hand: the `:baselineprofile` module drives the app's test-only `benchmark`
build type (release without R8, profileable, allowed the local Synapse) through cold start to the
conversation list, a scroll, and opening a conversation, signed in as Alice. To regenerate it after the
startup path changes materially, run the **Baseline profile** workflow
(`.github/workflows/baseline-profile.yml`) from the Actions tab, download its `baseline-profile` artifact,
and commit the two files over `app/src/main/baselineProfiles/`. The same workflow runs on pull requests that
touch the generator, and Android CI checks that the compiled profile is in the release APK.

## UI design and screenshots

- Use `app/src/main/java/dev/send/matrix/UiPreviews.kt` for static Compose previews.
- **The pictures in the README, the gallery and the store listing** come from
  `ShowcaseTest`, which draws Send's screens with made-up conversations in both
  themes. To update them (Android SDK and `pip install -r dev/readme/requirements.txt`,
  no emulator):

  ```sh
  dev/readme/screenshots.sh
  ```

  `dev/readme/frame.py` adds the phone and writes `docs/screenshots/*.webp` and
  `fastlane/.../images/{phone,tenInch}Screenshots`. It leaves a picture alone when less
  than 0.2% of it changed. `.github/workflows/screenshots.yml` does the same on every
  push to `main` that touches the app, and commits what changed; on a pull request it
  uploads the result as `Send-Showcase` instead. To show another screen, add a test to
  `ShowcaseTest` and its name to `SCREENS` in `frame.py`.
- The emulator tests capture fixtures and the live Synapse walkthrough at the emulator's
  own resolution; CI uploads them as `Send-UI-Screenshots`.
- `LargeScreenUiTest` resizes the emulator's display with `wm size` / `wm density` (reset after each test; the CI
  emulator caps each side at 1920px, so sizes are chosen by dp) to capture the list-detail layout at tablet size
  (`send-tablet-list-detail-device.png`), fold/unfold with a draft open (`send-fold-unfolded-device.png`,
  `send-fold-folded-device.png`) and a landscape phone; it runs in `LargeScreenFixtureActivity` (src/debug and
  src/minified only, never in release), which like `MainActivity` keeps running through size changes.
- The local Synapse is plain HTTP. `HttpsTest` therefore asks a public server how it signs people in, so that a build
  whose SDK can't check certificates fails; it needs the internet and signs in nowhere.
- A certificate that is known to be revoked is refused, but revocation lists are mostly on plain HTTP, which
  `network_security_config.xml` blocks, so in practice only what the server itself staples (OCSP) tells.
- `ZZZZBrowserSignInIntegrationTest` signs in with a token from Synapse in place of the browser. Signing in on an OAuth
  server (Matrix Authentication Service) isn't tested end to end.
- `docs/accessibility.md` holds the TalkBack/touch-target conventions and the
  WCAG contrast table for both themes; `AccessibilityUiTest` checks 200% font
  scale, 48dp targets and labels, and captures the `dark-*` screens. Recompute
  the table when a colour token changes.

## Store listing

- `fastlane/metadata/android/en-US/` is the F-Droid / Google Play listing. Changelogs are
  `changelogs/<versionCode>.txt`.
- The launcher icon's source is `docs/brand/send-icon.svg` (108-unit adaptive canvas, 66-unit safe zone);
  `res/drawable/ic_launcher_{background,foreground,monochrome}.xml` repeat its paths, so change both together.
  Render the store images from the SVGs:
  `rsvg-convert -w 512 -h 512 docs/brand/send-icon.svg -o fastlane/metadata/android/en-US/images/icon.png` and
  `rsvg-convert -w 1024 -h 500 docs/brand/send-feature-graphic.svg -o fastlane/metadata/android/en-US/images/featureGraphic.png`.
- The screenshots come from `ShowcaseTest` (see above); their headlines are `STORE` in
  `dev/readme/frame.py`. `StoreScreenshotsTest` still captures the main screens on the
  emulator (`send-store-*-device.png` in `Send-UI-Screenshots`).

## Google Messages comparison

`.github/workflows/messages-comparison.yml` runs Send's screenshot tests and a
scripted Google Messages session on the same `pixel_6` Google APIs emulator,
then uploads the `Messages-Comparison` artifact: side-by-side composites,
`report.md` (dp-measured element bounds from uiautomator dumps, dominant
palettes, transition timing from screen recordings), and the raw captures.
It runs on `main` pushes touching `app/src/main/**` or `dev/compare/**`, or on
demand via *Run workflow*.

- `dev/compare/capture-messages.sh` drives Messages: seeds SMS through the
  emulator modem, dismisses first-run prompts, captures screens.
- `dev/compare/compare.py` builds the report.
- The Messages APK comes from APKPure as a style/behaviour reference only and
  is never uploaded. Decompiled Google code must never be committed here (AGPL).
- `.github/workflows/messages-motion.yml` decompiles Messages on a runner and
  `dev/compare/motion_scan.py` recovers its springs, tweens and easing curves
  from the obfuscated bytecode (numbers only, `Messages-Motion-Specs`
  artifact). `SendMotion.kt` holds the resulting tokens.

Builds and automated tests remain in GitHub Actions. Debug APKs are available
from the `Send-debug-APK` artifact on a successful workflow run.

## Releases

`.github/workflows/release.yml` runs on every pushed `v*` tag (and on demand via
*Run workflow*, which builds and tests but publishes nothing).

**Versions.** The tag is the version: `vMAJOR.MINOR.PATCH` or
`vMAJOR.MINOR.PATCH-rc.N`. Gradle reads it from `-PsendVersion=` (the workflow
passes the tag) or else from `git describe --tags --match 'v*' --abbrev=0`;
without any tag the build is `0.0.0-dev` / versionCode 1. versionCode is
`MAJOR*1_000_000 + MINOR*10_000 + PATCH*100 + N` for `-rc.N` and `+ 99` for the
final release, so `v0.1.0-rc.1` is 10001 and `v0.1.0` is 10099 (MINOR and PATCH
stay below 100, N between 1 and 98). Release notes for a version code go in
`fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`; the workflow adds
that file to the GitHub Release when it exists.

**Automatic release candidates.** `.github/workflows/autorelease.yml` runs
after every green `Android CI` run on `main`: it tags that commit with the next
candidate (`-rc.N+1` after a candidate, `vX.Y.(Z+1)-rc.1` after a final release or `-rc.98`, the last one a version can have;
a commit that a `v*` tag already has is skipped) and starts release.yml on
the tag, so each candidate is a signed, R8-tested GitHub pre-release. Without a
changelog file for its version code, the release notes list the commits since
the previous tag. *Run workflow* cuts one right away; with "dry run" it only
shows the tag it would create.
Merges close together queue up (`queue: max`), so none is dropped while a release is
being built. Each run releases the newest commit on `main` that passed, so merges that queued up share one candidate;
a commit that a newer candidate already contains gets none of its own.

Nothing has to be tagged by hand, also not to skip numbers: the next candidate is
never below the version in `dev/release/next-at-least`. Android refuses to go back to
a lower version code, so when a phone got a test build numbered above the newest
release, put the number after it in that file and merge; that release comes out by
itself, and the ones after it count on from there. Better still, leave
`-PsendVersion=` out of test builds: they then have the newest release's number.

A failed `Android CI` run on `main` and a failed release run each get their failed jobs
run once more (`dev/release/follow-run.sh`). If that fails too, the workflow opens the
issue "Automatic release failed"; the next release that comes out closes it.

**Cutting a final release.** *Actions → Autorelease → Run workflow* with "final"
ticked, or:

```sh
gh workflow run autorelease.yml -f final=true
```

It turns the newest candidate's version into a final one (`v0.1.0-rc.19` →
`v0.1.0`). It refuses without the release key.

The workflow then builds `:app:assembleRelease :app:bundleRelease` with R8
(`app/proguard-rules.pro`), checks every APK with `apksigner verify --print-certs`
and the AAB with `jarsigner -verify`, checks that the APKs carry the tag's
version, compressed native libraries of the right ABI, and no
cleartext/local-Synapse allowance, and in parallel runs the whole
instrumentation suite against the disposable Synapse on the `minified` build type
(release R8 rules plus `app/proguard-minified-test.pro`, which only keeps what the
separate test APK links against; debug-signed, with the debug cleartext config;
the emulator gets its x86_64 split APK). Only when both pass does it create the
GitHub Release (a prerelease for `-rc.N`) with the APKs, the AAB, the R8
`mapping.txt.gz` (keep it: gzipped, it is the only way to read crash stack
traces from that build; `gunzip` it for `retrace`) and `SHA256SUMS.txt`. To
redo a tag, delete the GitHub Release and the tag
(`git push --delete origin v0.1.0-rc.1`), then push it again.

That suite lives in `.github/workflows/minified.yml`, and `Android CI` runs it on every pull request too, so a build
that only fails under R8 shows before it is merged and not as a release that never comes out.

To run the suite on the R8 build yourself in CI, pass
`-PsendTestBuildType=minified` and use `:app:connectedMinifiedAndroidTest`;
without the property tests run on `debug` as usual.

**APKs, AAB and stores.** The Rust SDK and the RTC core are large native
libraries (about 100 MB per ABI uncompressed), so release builds are packaged
for download size:

- With `-PsendAbiSplits=true` (release.yml) `assembleRelease` makes one APK per
  ABI (`arm64-v8a`, `armeabi-v7a`, `x86_64`) plus a universal APK with all three.
  They all share the tag's versionCode: they are for sideloading from GitHub
  Releases, where a user installs exactly one. Debug builds never split
  (`app-debug.apk` stays one file).
- Release APKs compress their native libraries (`useLegacyPackaging`), which
  Android extracts on install; debug keeps AGP's uncompressed default.
- 32-bit `x86` is left out of release APKs and the AAB: no minSdk 34 device
  needs it and matrix-rtc-android ships no x86 core.
- AGP strips the bundled `.so` files with the NDK pinned in `android.ndkVersion`
  (CI installs that version); the upstream libraries already ship stripped, so
  this mainly guards future dependencies.
- Google Play takes the AAB (`.aab`) and builds per-device APKs from it itself.
  AGP can't bundle while ABI splits are on, so release.yml runs `bundleRelease`
  in a second Gradle invocation without `-PsendAbiSplits` and checks that both
  produced the same R8 mapping.
- F-Droid builds from source with its own recipe. A plain
  `gradle assembleRelease` (no `-PsendAbiSplits`) gives one APK with the three
  ABIs, which is what F-Droid would ship under the tag's versionCode. Per-ABI
  F-Droid builds would need a distinct versionCode per ABI (F-Droid's
  `VercodeOperation` plus a matching override here), which the version contract
  does not provide today.

Measured composition of the signed rc.26 arm64 APK (42.0 MB; compressed sizes
inside the APK, so they add up to the download): `libmatrix_sdk_ffi.so`
21.5 MB, `libmatrix_rtc_ffi.so` 8.9 MB, dex 4.9 MB, `libmaplibre.so` 4.6 MB,
`res/` 1.1 MB (of which library call sounds are 0.7 MB and the three Google
Sans Flex weights 0.13 MB), `resources.arsc` 0.8 MB stored uncompressed for
mmap, assets 0.08 MB, everything else under 0.15 MB. The universal APK is
111.6 MB, so a per-ABI F-Droid build would cut that channel's download by
about 62% for arm64; that stays a channel/product call (distinct versionCode
per ABI, above), not something to force. Likewise MapLibre is the only
optional native library (street maps of shared places, `StreetMap.kt`); taking
it out would save the measured 4.6 MB (11%) but lose the feature, so that is a
product call too. The fonts are already a Latin-only subset (541 codepoints;
Cyrillic and other scripts fall back to system fonts), so subsetting further
would drop Latin Extended glyphs that names and messages use and degrade
rendering for at most 0.09 MB — not worth it, and size cuts must not trade
away perceived speed (instant previews, animations, rendering feel). Narrowing
the R8 keep rules in `app/proguard-rules.pro` might save a few hundred KB of
dex but risks reflection breakage the tests may not reach; it stays deferred
until there is a measured need. What was safe to drop — protobuf `.proto`
schemas and `DebugProbesKt.bin`, 43 KB compressed — is excluded in
`app/build.gradle.kts` and guarded in CI.

**Signing.** Gradle signs the release build only when `SEND_KEYSTORE_FILE`
(path), `SEND_KEYSTORE_PASSWORD`, `SEND_KEY_ALIAS` and `SEND_KEY_PASSWORD` are
set in the environment; otherwise it stays unsigned. No key is ever committed.

**The owner does this once**, on their own computer:

```sh
dev/release/setup-signing.sh
```

It creates the key, stores it and its password in `~/send-signing`, sets the four
repository secrets through the GitHub CLI and starts the first signed release. Back that folder up offline: every future
update must be signed with this key (or with the Play upload key, if Play App Signing
is used). It never replaces an existing key. By hand, the secrets go under *Settings →
Secrets and variables → Actions*:

| Secret | Value |
| --- | --- |
| `SEND_KEYSTORE_BASE64` | the keystore file, base64 on one line: `base64 -w0 send-release.jks` (macOS: `base64 -i send-release.jks`) |
| `SEND_KEYSTORE_PASSWORD` | the keystore password |
| `SEND_KEY_ALIAS` | the key's alias |
| `SEND_KEY_PASSWORD` | the key's password (the same as the store password for PKCS12) |

Setting only some of the four secrets fails the workflow. With none of them set,
the workflow generates a throwaway key for that run (certificate CN
`Send CI throwaway – NOT FOR DISTRIBUTION`), names the files
`Send-<version>-UNOFFICIAL-ci-signed.*` and puts a warning at the top of the
release notes. Such builds can't be updated by any other build (each run's key
is different and discarded) and must not be distributed. The first release signed
with the real key can't update them either: uninstall the test build first.

**Obtainium.** `dev/release/obtainium.py` prints the link behind "Get it on Obtainium"
in the README and in the notes of signed releases. It opens Obtainium with Send filled
in: candidates included, the APK for the phone's processor, and only files without
`UNOFFICIAL` in their name. `test_release.py` fails when the README's copy is out of date.

## Third-party notices

`app/src/main/assets/THIRD_PARTY_NOTICES.txt` (shown in *About & licenses*)
attributes everything the release APK bundles; the full license texts it names
are in `app/src/main/assets/licenses/` (`<SPDX id>.txt`, plus
`libwebrtc-LICENSE.md`, the license file of the WebRTC build inside the RTC
core). `dev/check-notices.sh` keeps it complete, and fails CI when:

- an artifact on `releaseRuntimeClasspath` (direct or transitive) has no entry:
  `Android CI` dumps `:app:dependencies --configuration releaseRuntimeClasspath`
  and prints the resolved, deduplicated `group:artifact:version` list;
- a native library in the APK (`lib/*/*.so`; the debug APK in `Android CI`, the
  release APK in `release.yml`) has no entry;
- `dev/notices/coverage.txt`, which maps artifacts (`group:artifact`, `group`,
  `group.*`) and `.so` names to entry headings, has a stale line or a heading the
  notices don't have;
- the notices state a `group:artifact:version` the build doesn't resolve;
- a license named on a `License:` or `- ` line has no text in `assets/licenses/`.

When a dependency is added or upgraded: take the license from the artifact's POM
(or upstream repository), add or extend the entry and its `coverage.txt` line,
and add the license text if it is new. When the Matrix Rust SDK or the RTC core
changes, regenerate the statically linked crate lists of its `.so` with
`dev/notices/native-crates.py <lib.so>` (from the AAR's `jni/arm64-v8a/`) and
replace the `- ` lines of that entry; for a new WebRTC build (the `WEBRTC_TAG`
of LiveKit's `webrtc-sys-build`) replace `libwebrtc-LICENSE.md` with the
release's `LICENSE.md`.
