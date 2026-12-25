# Send's copy of the RTC core

Calls run on [matrix-rust-rtc](https://github.com/element-hq/matrix-rust-rtc) (AGPL-3.0), which comes ready-built in
`io.element.android:matrix-rtc-android`. Send ships its own build of the native half, `libmatrix_rtc_ffi.so`: release
v0.6.1 with [patches](patches). The Kotlin half stays the published one.

**0001, connect while it rings.** As released, the core connects to the media server only after Answer: a token, a
websocket, then ICE, one after the other. Most of the wait after Answer is that. The patch lets Send have the
connection made while the phone rings (`MediaAhead.kt`), or as soon as Call is tapped; the call then takes it over.
Until then nothing is sent or received on it, and nobody is told: who is in a call is said by the Matrix room, not by
the media server. Only the own homeserver's media server is connected to ahead, so a stranger who rings learns nothing.

**0002 and 0003, sound after losing the network.** When the network is gone for a while in a call, the connection is made
anew, and as released the core then never asks for the others' sound again: the call says it is connected and stays
silent. 0003 asks again, 0002 is its test. Reported as
[matrix-rust-rtc #101](https://github.com/element-hq/matrix-rust-rtc/issues/101); both can go once a release has a fix.

**0004, hanging up while it connects.** Closing the call's room at the very instant its microphone or camera was being
published on it crashed the app. The patch keeps the two apart, and brings a test.

**0005, answering right after the ring.** The core could join before it had read who is in the call, find nobody there
and hang up at once. It now waits for the room's call members. Brings a test.

A build without this copy works too, without these changes. `MediaAhead` notices, and calls connect after Answer as before; so an ordinary
`./gradlew assembleDebug` needs no Rust.

| | |
| --- | --- |
| `build.sh <abi>` | builds it into `app/src/main/jniLibs`, which goes before the AAR's |
| `test.sh <directory>` | tests the changes, with a LiveKit server in Docker |
| `check.sh <so or apk>` | tells whether Send's copy is inside |
| `source.sh <directory>` | the sources with the patches applied |

In CI, `.github/actions/rtc-core` takes it from the cache, which the **RTC core** workflow fills on `main`, or builds it
(about 6 minutes per ABI). Releases fail without it.

## Moving to another version

The commit in `source.sh` has to be the version of `matrix-rtc-android` that Element Call Android resolves to, since the
Kotlin classes check that they fit. After an update there: change it, run `source.sh`, and if a patch no longer applies,
redo it in the sources and write it out with `git format-patch`.
