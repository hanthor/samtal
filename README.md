# Send

[![Android CI](https://github.com/hanthor/send-android/actions/workflows/android.yml/badge.svg)](https://github.com/hanthor/send-android/actions/workflows/android.yml)
[![License: AGPL-3.0-only](https://img.shields.io/badge/License-AGPL--3.0--only-blue.svg)](LICENSE)

**Messages that stay yours.** Send is an Android [Matrix](https://matrix.org)
client that looks and behaves like Google Messages — and every conversation is
end-to-end encrypted. It is built on the Matrix Rust SDK, with Element Call for
voice and video calls. Unencrypted rooms are never opened.

| Conversations | Chat | Details |
|---|---|---|
| [![Conversation list](docs/screenshots/conversations.png)](docs/screenshots/conversations.png) | [![Encrypted conversation](docs/screenshots/conversation.png)](docs/screenshots/conversation.png) | [![Group details](docs/screenshots/details.png)](docs/screenshots/details.png) |

## Features

**Messaging**
- Text, photos, videos, files and hold-to-record voice messages (slide up to
  record hands-free), with an in-app photo/video viewer.
- Voice message transcripts, made on the phone itself; phones without
  on-device speech recognition don't show the option.
- GIFs and stickers from the composer's Emoji / GIFs / Stickers panel, backed
  by Matrix image packs (yours, the room's, and packs you enabled from other
  rooms); add your own from your photos. Stickers show without a bubble and
  GIFs play in place.
- Long-press for reactions and Reply, Forward, Copy, Edit, Delete, Select more
  and Info; swipe a message to reply.
- Typing dots, "Read" / "Seen by N" receipts, link previews, a full emoji
  picker and search inside a conversation; older history loads as you scroll
  up, and a round button jumps back to the newest message, counting what
  arrived meanwhile.
- Encrypted direct chats and groups; star messages and find them later.
- Type @ in a group to mention someone: they are notified by name, and mentions
  show in bold.
- Unsent text is kept as a draft, also after a restart, and shows in the list as
  "Draft: …".
- Long-press a message → Remind me, for a notification about it later.
- Turn off read receipts or typing indicators in Settings.
- Verify someone by comparing emoji (conversation Details → End-to-end encrypted).
- Send your location once or share it live for up to 8 hours, or send a contact,
  encrypted; tap a reaction to see who left it.
- Suggested replies to common English messages, worked out on the device.
- A color theme per conversation, pinch to zoom the text, large emoji, and
  full-screen effects for festive messages (Settings can turn them off).
- Tap a picked photo to crop, turn or draw on it; text under a single photo or
  video goes out as its caption. Settings → Photo quality sends photos smaller
  (the default) or as the original file.
- Picked photos, videos and files wait in the composer beside your text until
  you tap Send (or hold it to schedule them together).
- Hold Send to schedule a message for later (quick times or a date and
  time); it waits on your phone, shows under the conversation with Send now /
  Update / Delete, and goes out encrypted when the time comes.

**Conversation list**
- Snippets, relative times and unread badges; search across every conversation's
  messages, on the device, with Unread, Starred and Groups filters. Messages that couldn't be sent are marked.
- A home screen widget with your newest conversations, and New chat on a long press
  of Send's icon.
- Snooze a conversation for a few hours, or until you turn it back on.
- Swipe to archive (or delete, mark read/unread — Settings → Swipe actions),
  long-press to select, pin, mark unread, mute, delete, block or report spam
  (Spam & blocked lists who you've blocked). Deleted conversations wait in
  the Trash for 30 days with Restore, Delete forever and Empty Trash.

**Calls and notifications**
- Voice and video calls through Element Call (MatrixRTC), registered with
  Android's own call system (Telecom), so watches, cars and headsets can answer
  and hang up; a call screen laid out like Google Meet's, with reactions, raised
  hands, screen sharing and picture-in-picture
- A full-screen incoming-call screen with Answer and Decline, "Calling…",
  "Call declined" and "No answer", and a missed-call notification with Call back.
- Conversation notifications with inline Reply and Mark as read, delivered by
  UnifiedPush or periodic background sync; per-conversation mute; bubbles
  (let a conversation float over other apps, from the notification's bubble
  settings).
- Share text, photos and files into Send from other apps.

**Account and security**
- Sign in with a QR code, SSO or password. Type a bare server
  (`reilly.asia`), a Matrix ID (`@you:reilly.asia`) or a URL — the server is
  found via `.well-known`, and password managers can fill the Matrix ID alone.
- Key backup with a recovery key, emoji verification of new devices,
  "Waiting for this message…" explanations for undecryptable messages, a
  device list with remote sign-out, and an encrypted on-device store.

**Look and feel**
- Google Messages layout and palette, light and dark themes, Messages-derived
  motion (screen transitions, springs, shared avatar, predictive back,
  collapsing Start chat button), two-pane layout on tablets and foldables,
  TalkBack labels and 200% font support.

## Screenshots

| Message actions | Swipe to reply | Voice message |
|---|---|---|
| [![Long-press actions](docs/screenshots/message-actions.png)](docs/screenshots/message-actions.png) | [![Reply preview](docs/screenshots/reply.png)](docs/screenshots/reply.png) | [![Locked voice recording](docs/screenshots/voice.png)](docs/screenshots/voice.png) |

| Link preview | Incoming call | Notification |
|---|---|---|
| [![Link preview card](docs/screenshots/link-preview.png)](docs/screenshots/link-preview.png) | [![Incoming call](docs/screenshots/incoming-call.png)](docs/screenshots/incoming-call.png) | [![Message notification](docs/screenshots/notification.png)](docs/screenshots/notification.png) |

| Select conversations | Device verification | Settings |
|---|---|---|
| [![Selection mode](docs/screenshots/selection.png)](docs/screenshots/selection.png) | [![Emoji verification](docs/screenshots/verification.png)](docs/screenshots/verification.png) | [![Settings](docs/screenshots/settings.png)](docs/screenshots/settings.png) |

| Welcome | Sign in | Dark theme |
|---|---|---|
| [![Onboarding](docs/screenshots/onboarding-hero.png)](docs/screenshots/onboarding-hero.png) | [![Homeserver setup](docs/screenshots/sign-in.png)](docs/screenshots/sign-in.png) | [![Dark conversation](docs/screenshots/dark.png)](docs/screenshots/dark.png) |

[![Tablet two-pane layout](docs/screenshots/tablet.png)](docs/screenshots/tablet.png)

Every image is captured by CI on the Android emulator from the real app — no
mockups. Each green run uploads the full set as the `Send-UI-Screenshots`
artifact; [the walkthrough](docs/SCREENSHOT_WALKTHROUGH.md) explains them.

## Install

Releases are published on the [Releases page](https://github.com/hanthor/send-android/releases)
with per-ABI APKs (arm64-v8a for most phones), an AAB and SHA-256 sums.
Builds signed with a key labelled `UNOFFICIAL-ci-signed` are test builds only.

## Build and verify

CI is the reference build and test run (to build locally, see
[DEVELOPMENT.md](DEVELOPMENT.md#building-and-testing-locally)):

- **[Android CI](.github/workflows/android.yml)** — assemble, unit tests, lint,
  then the full instrumentation suite on an emulator against a disposable
  Synapse with LiveKit/MatrixRTC (two test users, real encryption, calls,
  notifications, push registration, recovery and verification).
- **[Release](.github/workflows/release.yml)** — on a `v*` tag: R8-shrunk
  per-ABI APKs and AAB, the full suite run on a minified build, then a GitHub
  Release with the mapping file.
- **[Google Messages comparison](.github/workflows/messages-comparison.yml)** —
  drives Google Messages and Send on the same emulator and reports side-by-side
  screenshots and measured differences.

## Docs

- [ROADMAP.md](ROADMAP.md) — what's done, phase by phase, with the CI runs that verify it.
- [IMPLEMENTATION_STATUS.md](IMPLEMENTATION_STATUS.md) — implemented paths and known limits.
- [DEVELOPMENT.md](DEVELOPMENT.md) — local Synapse/MatrixRTC backend and comparison tooling.
- [ANDROID_INTEGRATIONS.md](ANDROID_INTEGRATIONS.md) — Android surfaces: bubbles, the widget and Android Auto messaging.
- [PRIVACY.md](PRIVACY.md) — what leaves the device and why; also shown in the app under About.
- [docs/accessibility.md](docs/accessibility.md) — accessibility checks and contrast ratios.
- [fastlane/metadata/android/en-US](fastlane/metadata/android/en-US) — store listing for F-Droid and Google Play.

## License

Send is licensed under the **GNU Affero General Public License v3.0 only**
(`AGPL-3.0-only`). See [LICENSE](LICENSE) for the full text.

The app links Element Call Android and the Matrix Rust RTC core, which are
dual-licensed `AGPL-3.0-only OR LicenseRef-Element-Commercial` by Element
Creations Ltd.; Send is distributed under the AGPL-3.0-only option. This
repository is the Corresponding Source for distributed builds. Other bundled
libraries are listed in
[app/src/main/assets/THIRD_PARTY_NOTICES.txt](app/src/main/assets/THIRD_PARTY_NOTICES.txt)
and in the app under About & licenses.
