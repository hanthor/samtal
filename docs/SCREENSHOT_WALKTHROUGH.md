# Gallery

Send's own screens with made-up people, in the light and the dark theme.
`ShowcaseTest` draws them on the JVM and `dev/readme/frame.py` adds the phone, its
status bar and its gesture bar; the
[Screenshots workflow](../.github/workflows/screenshots.yml) updates them when a
screen changes ([how it works](../DEVELOPMENT.md#ui-design-and-screenshots)).

## Conversations

The list: pinned first, unread in bold, Start chat within reach of a thumb.

<img src="screenshots/chats-light.webp" width="270" alt="Conversations, light"> <img src="screenshots/chats-dark.webp" width="270" alt="Conversations, dark">

## Conversation

Grouped bubbles, a photo with its caption, a reply, reactions and Read.

<img src="screenshots/conversation-light.webp" width="270" alt="Conversation, light"> <img src="screenshots/conversation-dark.webp" width="270" alt="Conversation, dark">

## Group

Names and pictures beside messages, a mention, and a voice message with its transcript.

<img src="screenshots/group-light.webp" width="270" alt="Group, light"> <img src="screenshots/group-dark.webp" width="270" alt="Group, dark">

## Chat theme and emoji panel

One chat in Teal, with the Emoji / GIFs / Stickers panel.

<img src="screenshots/theme-light.webp" width="270" alt="Chat theme and emoji panel, light"> <img src="screenshots/theme-dark.webp" width="270" alt="Chat theme and emoji panel, dark">

## Photo editor

Tap a photo waiting in the composer to crop, turn or draw on it.

<img src="screenshots/photo-editor-light.webp" width="270" alt="Photo editor, light"> <img src="screenshots/photo-editor-dark.webp" width="270" alt="Photo editor, dark">

## Video call

A group call; the ring marks who is speaking.

<img src="screenshots/video-call-light.webp" width="270" alt="Video call, light"> <img src="screenshots/video-call-dark.webp" width="270" alt="Video call, dark">

## Incoming call

Fills the screen, also over the lock screen.

<img src="screenshots/incoming-call-light.webp" width="270" alt="Incoming call, light"> <img src="screenshots/incoming-call-dark.webp" width="270" alt="Incoming call, dark">

## Details

People, media, theme, snooze and notifications.

<img src="screenshots/details-light.webp" width="270" alt="Details, light"> <img src="screenshots/details-dark.webp" width="270" alt="Details, dark">

## Settings

<img src="screenshots/settings-light.webp" width="270" alt="Settings, light"> <img src="screenshots/settings-dark.webp" width="270" alt="Settings, dark">

## Welcome

The first screen of a new install.

<img src="screenshots/welcome-light.webp" width="270" alt="Welcome, light"> <img src="screenshots/welcome-dark.webp" width="270" alt="Welcome, dark">

## Tablet

The list and the open conversation side by side, on tablets and unfolded foldables.

<img src="screenshots/tablet-light.webp" width="800" alt="Tablet, light">

<img src="screenshots/tablet-dark.webp" width="800" alt="Tablet, dark">

## Pictures from the real server run

The emulator tests also take screenshots, of fixtures and of the walkthrough against a
real Synapse: Alice signs in, starts an encrypted chat with Bob, and they exchange
messages, reactions, a captioned photo, a voice message and calls. Every `Android CI`
run uploads those as `Send-UI-Screenshots`. They are evidence for reviewers rather than
pictures for a page: 320×640 pixels, on the emulator's software renderer.
