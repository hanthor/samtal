<div align="center">

<img src="docs/brand/send-icon-rounded.svg" width="96" alt="">

# Samtal

### The Matrix messenger that looks like it came with your phone.

Google Messages' look, feel and motion. End-to-end encrypted by default.<br>
On an account and a server you choose.

<a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522io.github.hanthor.samtal%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Fhanthor%252Fsend-android%2522%252C%2522author%2522%253A%2522hanthor%2522%252C%2522name%2522%253A%2522Samtal%2522%252C%2522preferredApkIndex%2522%253A0%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522includePrereleases%255C%2522%253Atrue%252C%255C%2522fallbackToOlderReleases%255C%2522%253Atrue%252C%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522%255ESend-%255B0-9.%255D%252B%2528-rc%255C%255C%255C%255C.%255B0-9%255D%252B%2529%253F-%2528arm64-v8a%257Carmeabi-v7a%257Cx86_64%2529%255C%255C%255C%255C.apk%2524%255C%2522%252C%255C%2522autoApkFilterByArch%255C%2522%253Atrue%252C%255C%2522versionExtractionRegEx%255C%2522%253A%255C%2522%255Ev%2528.%252B%2529%2524%255C%2522%252C%255C%2522matchGroupToUse%255C%2522%253A%255C%25221%255C%2522%252C%255C%2522versionDetection%255C%2522%253Atrue%252C%255C%2522about%255C%2522%253A%255C%2522End-to-end%2520encrypted%2520Matrix%2520messages%2520and%2520calls%2520that%2520look%2520at%2520home%2520on%2520Android.%255C%2522%257D%2522%257D"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" height="54" alt="Get it on Obtainium"></a>

[![Release](https://img.shields.io/github/v/release/hanthor/send-android?include_prereleases&label=release&color=415F91)](https://github.com/hanthor/send-android/releases)
[![Android 14+](https://img.shields.io/badge/Android-14%2B-376934)](#get-send)
[![Android CI](https://github.com/hanthor/send-android/actions/workflows/android.yml/badge.svg)](https://github.com/hanthor/send-android/actions/workflows/android.yml)
[![License: AGPL-3.0-only](https://img.shields.io/badge/license-AGPL--3.0--only-415F91)](LICENSE)

<picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/hero-dark.webp"><img src="docs/screenshots/hero-light.webp" width="900" alt="Samtal's conversation list, an encrypted chat with a photo and reply, and a group with a transcribed voice message"></picture>

</div>

## Native, down to the springs

Most Matrix apps bring their own idea of a messenger to your phone. Samtal goes the
other way: it sets out to be the most at-home Matrix client on Android, by
measuring itself against Google Messages.

- **Same layout, measured.** A workflow runs Google Messages and Samtal on the same
  emulator and compares bounds, colors and timing side by side.
- **Same motion.** Springs, easing curves and thresholds match Messages': swipes
  that catch, the avatar that travels into the chat, predictive back, the Start
  chat button that folds away as you scroll.
- **Same Android.** Conversation notifications with inline reply, bubbles, direct
  share, a home screen widget, two panes on tablets and foldables, TalkBack and
  200% text.
- **All Kotlin and Compose.** No web view around a web app, for chats or for calls.

<div align="center">

<picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/tablet-dark.webp"><img src="docs/screenshots/tablet-light.webp" width="820" alt="Samtal on a tablet: the conversation list beside an open chat"></picture>

</div>

## Made for conversations

<table>
<tr>
<td align="center" width="33%"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/group-dark.webp"><img src="docs/screenshots/group-light.webp" width="250" alt="Group chat with a voice message and its transcript"></picture><br><b>Read a voice message</b><br>Transcribed on your phone. The audio never leaves it.</td>
<td align="center" width="33%"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/theme-dark.webp"><img src="docs/screenshots/theme-light.webp" width="250" alt="A teal chat theme with the emoji panel open"></picture><br><b>A color for everyone</b><br>Themes per chat, GIFs, stickers, reactions and effects.</td>
<td align="center" width="33%"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/photo-editor-dark.webp"><img src="docs/screenshots/photo-editor-light.webp" width="250" alt="Drawing on a photo before sending it"></picture><br><b>Edit, then send</b><br>Crop, turn and draw. Add a caption. Pick the quality.</td>
</tr>
<tr>
<td align="center"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/video-call-dark.webp"><img src="docs/screenshots/video-call-light.webp" width="250" alt="A group video call with five people"></picture><br><b>Calls, together</b><br>Voice and video, one to one or in groups, with screen sharing and raised hands.</td>
<td align="center"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/incoming-call-dark.webp"><img src="docs/screenshots/incoming-call-light.webp" width="250" alt="An incoming video call filling the screen"></picture><br><b>It rings like a phone</b><br>Over the lock screen, through Android's own call system, so a watch, car or headset can answer.</td>
<td align="center"><picture><source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/details-dark.webp"><img src="docs/screenshots/details-light.webp" width="250" alt="Details of a group: people, media, theme and notifications"></picture><br><b>Everything in reach</b><br>Media, starred messages, snooze and people, one tap from the chat.</td>
</tr>
</table>

Also here: replies, edits, @mentions, drafts, reminders, scheduled messages, live
location, smart replies, search across every chat, archive, trash and swipe actions.
**[See everything Samtal does →](docs/FEATURES.md)**

## Yours, not ours

- **Encrypted by default.** Every chat you start is end-to-end encrypted. Public rooms
  that aren't are clearly marked.
- **Any Matrix server.** matrix.org, a friend's or your own. Sign in with a QR code,
  single sign-on or a password.
- **Push on your terms.** Notifications arrive at once, through
  [UnifiedPush](https://unifiedpush.org) without Google or through Google Play services.
  Messages are never in them, and what Google passes on is encrypted for your phone.
- **Nothing to sell.** No ads, no analytics, no crash reporting, no Samtal account.

[PRIVACY.md](PRIVACY.md) lists everything that leaves your phone, and why.

## Get Samtal

**With [Obtainium](https://obtainium.imranr.dev) (recommended):** install Obtainium, then
[add Samtal](https://apps.obtainium.imranr.dev/redirect?r=obtainium%3A%2F%2Fapp%2F%257B%2522id%2522%253A%2522io.github.hanthor.samtal%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Fhanthor%252Fsend-android%2522%252C%2522author%2522%253A%2522hanthor%2522%252C%2522name%2522%253A%2522Samtal%2522%252C%2522preferredApkIndex%2522%253A0%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522includePrereleases%255C%2522%253Atrue%252C%255C%2522fallbackToOlderReleases%255C%2522%253Atrue%252C%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522%255ESend-%255B0-9.%255D%252B%2528-rc%255C%255C%255C%255C.%255B0-9%255D%252B%2529%253F-%2528arm64-v8a%257Carmeabi-v7a%257Cx86_64%2529%255C%255C%255C%255C.apk%2524%255C%2522%252C%255C%2522autoApkFilterByArch%255C%2522%253Atrue%252C%255C%2522versionExtractionRegEx%255C%2522%253A%255C%2522%255Ev%2528.%252B%2529%2524%255C%2522%252C%255C%2522matchGroupToUse%255C%2522%253A%255C%25221%255C%2522%252C%255C%2522versionDetection%255C%2522%253Atrue%252C%255C%2522about%255C%2522%253A%255C%2522End-to-end%2520encrypted%2520Matrix%2520messages%2520and%2520calls%2520that%2520look%2520at%2520home%2520on%2520Android.%255C%2522%257D%2522%257D).
It picks the right file for your phone and offers every new release.

**By hand:** take the APK from the
[releases page](https://github.com/hanthor/send-android/releases). `arm64-v8a` fits almost
every phone.

You need Android 14 or newer and a Matrix account. Samtal is in active development, so
releases are candidates (`-rc`) for now.

> [!NOTE]
> Files with `UNOFFICIAL-ci-signed` in their name are test builds signed with a one-time
> key. No other build can update them, so Obtainium skips them. Releases from `v0.1.0-rc.21` on
> are signed with Samtal's own key and update each other.

> [!IMPORTANT]
> Samtal's app ID changed from `dev.send.matrix` to `io.github.hanthor.samtal`. Android takes
> that for another app, so an older Samtal or Send can't update to it. Add Samtal once more with
> the link above and sign in with your recovery key at hand. Once your messages are there, remove
> the old app, on the phone and in Obtainium: until then both ring and notify.

## Under the hood

Samtal is built on the [Matrix Rust SDK](https://github.com/matrix-org/matrix-rust-sdk) and
[Element Call](https://github.com/element-hq/element-call-android), with Jetpack Compose on
top. Every change runs against a real Synapse and LiveKit server on an emulator: two people,
real encryption, calls, push, recovery and verification. When `main` passes, the next
release candidate is tagged, built, tested again in its optimized form and published.

The pictures on this page are drawn by [a test](app/src/test/java/dev/send/matrix/ShowcaseTest.kt)
from the app's own screens, with made-up people, and update themselves when a screen
changes. Only the phone around them is added.

| | |
|---|---|
| [Features](docs/FEATURES.md) | Everything Samtal does |
| [Gallery](docs/SCREENSHOT_WALKTHROUGH.md) | Every screen, light and dark |
| [Roadmap](ROADMAP.md) | What's done, what's next |
| [Development](DEVELOPMENT.md) | Building, testing, releasing |
| [Implementation status](IMPLEMENTATION_STATUS.md) | How each part works, and known limits |
| [Android integrations](ANDROID_INTEGRATIONS.md) | Notifications, bubbles, widget, Android Auto |
| [Languages](docs/languages.md) | How texts and translations work |
| [Web trial](web/README.md) | Samtal in a browser: what works, how to build it |
| [Accessibility](docs/accessibility.md) | What is checked, and contrast ratios |

Found a bug or missing something? [Open an issue](https://github.com/hanthor/send-android/issues).

## License

Samtal is licensed under the **GNU Affero General Public License v3.0 only**
(`AGPL-3.0-only`). See [LICENSE](LICENSE) for the full text.

The app links Element Call Android and the Matrix Rust RTC core, which are
dual-licensed `AGPL-3.0-only OR LicenseRef-Element-Commercial` by Element
Creations Ltd.; Samtal is distributed under the AGPL-3.0-only option. This
repository is the Corresponding Source for distributed builds. Other bundled
libraries are listed in
[app/src/main/assets/THIRD_PARTY_NOTICES.txt](app/src/main/assets/THIRD_PARTY_NOTICES.txt)
and in the app under About & licenses.

Samtal is an independent project. It isn't affiliated with or endorsed by Google, Element or
the Matrix.org Foundation, and uses no code or artwork from Google Messages.
