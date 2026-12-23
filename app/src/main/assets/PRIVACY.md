# Send privacy policy

Last updated: 2026-12-23. Applies to Send for Android (`dev.send.matrix`).

Send is a Matrix client. It has no servers of its own and no account system of
its own: you sign in to a Matrix homeserver that you choose, and almost all of
Send's network traffic goes to that homeserver. The people who run your
homeserver can see what any Matrix homeserver sees (your account, your rooms,
who you talk to and when, and the content of unencrypted messages). Read your
homeserver's own privacy policy too.

Send contains no analytics, no crash reporting, no advertising and no tracking
SDKs. The Matrix SDK is started with Sentry turned off and logs only to the
device log (logcat); nothing is uploaded. If you turn on detailed logs under
Settings → Developer options, Send also keeps a detailed log in its own storage
for about a day; turning them off deletes it. A log only leaves your device when
you share it from there, to where you choose. Send first replaces Matrix IDs,
server names, addresses and sign-in tokens in it, but names of people or files
can remain.

## What leaves your device, and where it goes

### Your homeserver

- **Sign-in.** If you type a server name or a Matrix ID instead of a full URL,
  Send asks `https://<server>/.well-known/matrix/client` which homeserver to
  use. Your password, or the result of a QR-code sign-in, goes to that
  homeserver.
- **Messages, rooms and keys.** Everything a Matrix client does goes to your
  homeserver through the Matrix Rust SDK: sync, messages, reactions, read
  receipts, typing notifications, profile changes, room settings, and the
  end-to-end encryption keys and key backup the protocol needs. Messages in
  encrypted rooms are encrypted on your device before they are sent. Rooms
  that aren't, such as public ones, are marked "Not encrypted": your homeserver
  and those of the other people there can read and keep what is written.
- **Read receipts and typing.** With "Send read receipts" off (Settings), how
  far you have read still goes to your homeserver, so that your other devices
  show it, but it isn't passed on to the people you write with. With "Show
  typing indicators" off, no typing notice is sent.
- **Mentions.** Whom you mention with @ is part of the encrypted message.
- **Polls.** Questions, answers and votes are encrypted like messages. Your
  homeserver can tell that you sent something about a poll, not what you chose.
  Everyone in the conversation receives who voted for what, also in a poll that
  shows its results only at the end: Send hides it, another app might not.
- **Media.** Photos, videos, files and voice messages you send are uploaded to
  your homeserver (encrypted first in encrypted rooms). Media you see is
  downloaded from your homeserver. With Photo quality on "Optimized for chat"
  (the default), camera photos (JPEG and HEIC) go out without the place they
  were taken; with "Original quality", and for other files, whatever is stored
  in the file goes along.
- **Voice message transcripts.** When you tap "View transcript", your phone's
  own speech recognition listens to the clip. Send only uses recognition that
  works on the phone, and doesn't offer transcripts where there is none, so
  the clip isn't sent to anyone for this. Your phone may download the speech
  model for your language. Transcripts aren't saved.
- **Reading aloud.** When you tap "Read aloud", the text goes to the
  text-to-speech engine chosen in your phone's settings. Send picks a voice
  that works on the phone. If the engine only has voices that need the network,
  or doesn't say, Send asks first, because the engine may then send the text to
  its maker. To choose the voice, Android's text classifier on the phone tells
  which language a message is in.
- **Translations.** Translate uses only the translation that your phone does
  itself, and isn't offered on phones without it, so the text of a message
  isn't sent to anyone for this. Android's text classifier on the phone tells
  which language a message is in. Android may download a language when you ask
  for it in its settings. Translations aren't saved.
- **Link previews.** When "Show web link previews" is on (Settings → Automatic
  previews; on by default), Send asks your homeserver for a preview of the
  first link in a message. Your homeserver then fetches that web page, so it
  learns the links in your messages, including in encrypted rooms. Turn the
  setting off to stop this.
- **Devices.** The Devices page lists your sessions and signs other sessions
  out through your homeserver; the password you type to confirm goes only to
  your homeserver.
- **Background sync.** Without push notifications Send checks your homeserver
  for new messages about every 15 minutes.

### Street maps

Shared places show on a map made from OpenStreetMap data. Your phone fetches it
from OpenFreeMap (`tiles.openfreemap.org`, delivered through Cloudflare) when a
shared place is on screen or you are about to share yours. The request shows the
area of the map, to within a kilometre or two, and your IP address; it carries
nothing about your account, the conversation or whose place it is. OpenFreeMap
[says](https://openfreemap.org/privacy/) that its access logs hold neither
addresses nor what was asked for. Turn "Show street maps" off (Settings →
Automatic previews) and Send draws its own sketch and asks no one. Map areas
you have seen are kept in Send's private storage so they load faster, and are
deleted when you sign out.

### Single sign-on

If you sign in with single sign-on, or your homeserver asks you to confirm a
device sign-out in the browser, Send opens your homeserver's page in a browser
Custom Tab. That page and any identity provider it sends you to are outside
Send; your browser's own privacy policy applies.

### Push notifications

Pushes reach your phone through a UnifiedPush distributor app that you install
(for example ntfy) or, where none is installed, through Google Play services.
You can choose in Settings → Notifications, or turn push off: with "Background
sync only", Send asks your homeserver itself about every 15 minutes.

With Google Play services:

- Google Play services give Send a token for your phone. Send registers it as a
  pusher on your homeserver, with the public key that pushes are encrypted for.
- Your homeserver sends the room ID, the event ID and your unread count to
  Send's push gateway, a small program run by Send's maintainer on Cloudflare
  (`push-gateway/` in the source code). It encrypts the two IDs for your phone,
  hands them to Google's push server and forgets them. It stores nothing, and
  logs only that a push failed, not whose.
- Google can tell that this phone has Send and when a push arrives, but can't
  read the push. The message itself is never in it: Send fetches it from your
  homeserver and decrypts it on the phone.
- Versions of Send built by others only offer this with a gateway of their own.

With a UnifiedPush distributor:

- Your distributor gives Send an endpoint URL. Send asks the push server behind
  that URL whether it is a Matrix gateway (`GET /_matrix/push/v1/notify`). If
  it is not, Send uses the public UnifiedPush gateway
  `https://matrix.gateway.unifiedpush.org`.
- Send registers a pusher on your homeserver with that gateway URL, your
  endpoint, the app name "Send", the device name "Send on <phone model>" and
  your language.
- Pushes use the `event_id_only` format: your homeserver sends only the room ID,
  the event ID and your unread count through the gateway and your
  distributor's push server, never message content or sender names. Send then
  fetches the message from your homeserver itself.
- With several accounts, each has an endpoint of its own, registered with its
  own homeserver. The push server can see that they belong to
  the same phone; the homeservers aren't told of each other.

### Searching messages

Search looks through the text of your messages on the device itself: Send keeps
an index of them beside the message store, encrypted with a key derived from the
store's, and fills it from your homeserver's history while you search. What you
search for isn't sent anywhere. Signing out deletes the index.

### Suggested replies

The short answers offered over the text field come from a fixed list of phrases
in the app. Nothing about your messages leaves the device for them, and nothing
is learned from what you pick. Settings → Suggest replies turns them off.

### Calls (Element Call)

Voice and video calls use the native Element Call Android library and
MatrixRTC.

- Call signalling (membership, rings, encryption keys) travels as Matrix events
  through your homeserver.
- Media goes to the LiveKit server your homeserver advertises (MatrixRTC
  transport discovery, or `rtc_foci` in its `.well-known`). Send asks your
  homeserver for an OpenID token and gives it to that server's authorisation
  service (lk-jwt-service) to get a call token; the LiveKit server then relays
  the call's audio and video, which is end-to-end encrypted between
  participants. Whoever runs that server sees who is in a call, when, and
  network metadata such as your IP address.
- The library is native code, not a web page: it does not load a web app,
  remote configuration or remote assets, and it sends no analytics or crash
  reports. It can hand call statistics to the app that uses it; Send doesn't
  take them, so they are dropped on your device. (Checked against the Element
  Call Android `v0.2.0` and matrix-rust-rtc `v0.6.1` sources.)

### Chat themes, muted and snoozed conversations, translation choices

The color theme you pick for a conversation, until when you muted it, until
when you snoozed it (with the time of its newest message then), and whether it
offers translations are kept in your account data on your homeserver so your
other devices follow. Your homeserver's operator can read them; nobody else in the
conversation can.

### Labels

Labels you put on conversations are room tags in your account on your
homeserver, and whether a label hides or silences its conversations is kept in
your account data, so your other devices follow. Your homeserver's operator can
read both, names included; nobody else in the conversation can. The last state,
and which network a bridged conversation comes from, is also kept on your
device, encrypted like your session, until you sign out.

### Bridged conversations

If you or your homeserver run a bridge to another network, such as WhatsApp,
messages are encrypted between Send and the bridge. The bridge reads them and
passes them on, and that network's own policy applies there. Send marks such
conversations and says so in their details.

### Links and files you open

Tapping a link opens it in your browser. Opening an attachment hands a
read-only copy to the app you pick. Those apps have their own policies.

## What stays on your device

- **Matrix data.** The Matrix SDK keeps its databases (rooms, messages, your
  encryption keys) in Send's private app storage. Their contents are
  encrypted with a random key that is itself encrypted by an AES-GCM key held
  in Android Keystore. Table and entry names stay readable, and one of them
  in the encryption database contains your own Matrix ID.
- **Your session.** Your access token, user ID, device ID and homeserver are
  saved encrypted with the same Keystore key, so Send can reopen your account
  after a restart.
- **Drafts and the widget.** Text you haven't sent, and the conversations last
  shown on Send's home screen widget (names and newest messages), are saved
  encrypted the same way. Anyone who sees your home screen can read the widget;
  Send shows nothing there unless you add it. Which threads have replies you
  haven't read (IDs and times, no text) is saved encrypted, too.
- **Reminders and scheduled messages.** A reminder keeps a copy of its message,
  and a scheduled message its text and attachments, in Send's private app
  storage until the time comes. With Undo send on, every message waits there
  for the seconds you chose. None of it is sent to a server early.
- **Quiet hours.** The hours and days you set for each account, and the people
  and groups that may still alert you then, are kept on this phone only.
- **Nudges.** Send finds questions left open in the conversation list on this
  phone and tells no server. It keeps which nudges you dismissed (the
  conversation and the time of its message), here only.
- **Media cache.** Media you open is cached, decrypted, in Send's private cache
  folder so it can be shown and handed to viewer apps. Profile and group
  pictures you have seen are kept there too, up to 32 MB for each account; the
  ones not shown for longest go first.
- **Preferences.** Theme, sounds, link previews, recent emoji, the push
  endpoint and gateway, and which notifications were already shown. How Send
  looks and behaves, such as the theme, Undo send and whether nudges show, is
  one setting for all accounts on this phone.
- **Several accounts.** Send keeps a list of your accounts (Matrix ID, name and
  picture address) and each one's data apart. All accounts in one list are put
  together on this phone; no homeserver learns of your other accounts from it.
- **App lock.** Whether Send asks for your fingerprint, face or screen lock,
  what notifications may say, and which conversations you locked are kept only
  on this device. The app lock is for all of Send; a conversation is locked for
  the account you locked it in. Android checks your fingerprint or face and
  only tells Send
  whether it was you. The lock keeps people who hold your unlocked phone out of
  Send's screens; it adds no encryption, whoever knows your phone's screen lock
  can open Send, and your other devices aren't locked. While it is on the
  widget shows no conversations. Calls still ring and can be answered.
- **No backups.** Send sets `android:allowBackup="false"`, so Android does not
  copy any of this into cloud or device-transfer backups.
- **Sign out** deletes the Matrix database, the media cache (with its
  profile pictures), the saved session, drafts, reminders, scheduled messages, quiet hours, dismissed nudges, what
  the widget showed, which conversations were locked, and the Keystore key.
  Another account on the same phone has its own of each of these and keeps
  them. Uninstalling Send deletes everything.

Your recovery key is shown to you once and is never stored by Send. You can
replace it with a new one; the old one then stops working. If you reset your
encryption identity, the key backup on your homeserver is deleted, and people
you share conversations with are told that your identity changed. Your account
password, if your homeserver asks for it, goes only to your homeserver.

## Permissions

- **Internet**: to talk to your homeserver and the servers above.
- **Camera** (asked when needed): to scan a sign-in QR code and for video
  calls.
- **Microphone** (asked when needed): for voice messages and calls. Android
  also asks for it to transcribe a voice message, which records nothing.
- **Notifications**: to show messages and incoming calls.
- **Full-screen intent**: to show an incoming call over the lock screen.
- **Biometrics**: to ask for your fingerprint or face for the app lock, if you
  turn it on.

- **Location** (asked when needed): only when you choose One-time location or
  Real-time location among the attachments. Send asks Android for your position once, shows it to you, and
  sends it, encrypted like any message, only after you tap Send. "Approximate"
  works too. Opening a shared place hands it to your maps app.
  With Real-time location, Send keeps sending where you are for the time you
  pick (an hour, the rest of the day, a time of your own, or until you turn it
  off), also while it is closed, behind a notification that can stop it. The places are encrypted; that you share, since when and for how
  long is not, so your homeserver sees it. Sharing ends when you stop it, when
  the time is up or when you sign out. Matrix needs an end time for every share,
  so "until you turn this off" ends after a year at the latest.

Send does not ask for storage or phone-state access. To send a contact you
pick one in your phone's own contacts list, and Send gets that one name and
number.

**Contacts** are only read if you tap "Find people in your contacts" in New chat
and allow it. Send then looks for contacts that have a Matrix address, to list
them there, to show in someone's card that you know them, and to tell Android
which contact a notification is from, so that Do Not Disturb can let them
through. What it finds stays in memory on your phone: it isn't stored or sent
to your homeserver or anyone else. "Add to contacts" needs no permission: it
opens your contacts app with the person's name and address filled in, and you
save them there.

A photo you choose as a chat's wallpaper is copied into Send on this phone and
isn't sent anywhere. Which color or drawn wallpaper you chose is kept in your
account on your homeserver, so that your other devices show it. A GIF or sticker
from your keyboard's own search comes from your keyboard, under its maker's
privacy policy, and goes out as a picture like any other.

## Children

Send is a general-purpose messenger and is not directed at children.

## Changes and contact

Changes to this policy are made in the open in the Send repository and ship
with the app. Questions or concerns: open an issue at
https://github.com/hanthor/send-android/issues
