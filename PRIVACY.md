# Samtal privacy policy

Last updated: 2026-12-25. Applies to Samtal for Android (`io.github.hanthor.samtal`)
and, as far as "Samtal in the browser" below says, to its web version.

Samtal is a Matrix client. It has no servers of its own and no account system of
its own: you sign in to a Matrix homeserver that you choose, and almost all of
Samtal's network traffic goes to that homeserver. The people who run your
homeserver can see what any Matrix homeserver sees (your account, your rooms,
who you talk to and when, and the content of unencrypted messages). Read your
homeserver's own privacy policy too.

Samtal contains no analytics, no crash reporting, no advertising and no tracking
SDKs. The Matrix SDK is started with Sentry turned off and logs only to the
device log (logcat); nothing is uploaded. If you turn on detailed logs under
Settings → Developer options, Samtal also keeps a detailed log in its own storage
for about a day; turning them off deletes it. A log only leaves your device when
you share it from there, to where you choose. Samtal first replaces Matrix IDs,
server names, addresses and sign-in tokens in it, but names of people or files
can remain.

## What leaves your device, and where it goes

### Your homeserver

- **Sign-in.** If you type a server name or a Matrix ID instead of a full URL,
  Samtal asks `https://<server>/.well-known/matrix/client` which homeserver to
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
  shows its results only at the end: Samtal hides it, another app might not.
- **Media.** Photos, videos, files and voice messages you send are uploaded to
  your homeserver (encrypted first in encrypted rooms). Media you see is
  downloaded from your homeserver. With Photo quality on "Optimized for chat"
  (the default), camera photos (JPEG and HEIC) go out without the place they
  were taken; with "Original quality", and for other files, whatever is stored
  in the file goes along.
- **Voice message transcripts.** When you tap "View transcript", your phone's
  own speech recognition listens to the clip. Samtal only uses recognition that
  works on the phone, and doesn't offer transcripts where there is none, so
  the clip isn't sent to anyone for this. Your phone may download the speech
  model for your language. Transcripts aren't saved.
- **Reading aloud.** When you tap "Read aloud", the text goes to the
  text-to-speech engine chosen in your phone's settings. Samtal picks a voice
  that works on the phone. If the engine only has voices that need the network,
  or doesn't say, Samtal asks first, because the engine may then send the text to
  its maker. To choose the voice, Android's text classifier on the phone tells
  which language a message is in.
- **Translations.** Translate uses only the translation that your phone does
  itself, and isn't offered on phones without it, so the text of a message
  isn't sent to anyone for this. Android's text classifier on the phone tells
  which language a message is in. Android may download a language when you ask
  for it in its settings. Translations aren't saved.
- **Link previews.** When "Show web link previews" is on (Settings → Automatic
  previews; on by default), Samtal asks your homeserver for a preview of the
  first link in a message. Your homeserver then fetches that web page, so it
  learns the links in your messages, including in encrypted rooms. Turn the
  setting off to stop this. Some messages, such as those from bridges, bring
  their previews along; then nothing is asked for.
- **Devices.** The Devices page lists your sessions and signs other sessions
  out through your homeserver; the password you type to confirm goes only to
  your homeserver.
- **Searching for people.** What you type to find someone in New chat, or in the
  search when you share into Samtal, is also searched for in your homeserver's
  user directory.
- **Background sync.** Without push notifications Samtal checks your homeserver
  for new messages about every 15 minutes.

### Beeper

Only if you choose "Sign in with Beeper": Samtal sends your email address and
the code you type to Beeper (`api.beeper.com`), which emails you the code and
signs you in. Samtal keeps neither. On a Beeper account, opening view-once
media or loading media that a network held back also asks Beeper which bridges
your account has, with your account's access token, and passes the request to
the bridge through Beeper's Matrix server.

Typing a phone number in international form in New chat (not while making a
group) asks Beeper which bridges your accounts there have, with each one's
access token, before you tap anything. The number isn't part of that request,
but like other text typed there it is searched for in your homeserver's user
directory. Tapping "Message … on WhatsApp" (or Signal or Telegram) sends the
number through Beeper's Matrix server to that bridge, and so to that network,
also if it belongs to someone who doesn't use it.

Opening Settings → Bridges, which a Beeper account has, asks Beeper
(`api.beeper.com`) which bridges your account has, with your account's access
token, and then asks each of those bridges how it is connected, with your user
ID, through Beeper's Matrix server. The answers name your logins on those
networks, such as phone numbers. Samtal shows them and doesn't store them.

Beeper's own privacy policy applies.

### Street maps

Shared places show on a map made from OpenStreetMap data. Your phone fetches it
from OpenFreeMap (`tiles.openfreemap.org`, delivered through Cloudflare) when a
shared place is on screen or you are about to share yours. The request shows the
area of the map, to within a kilometre or two, and your IP address; it carries
nothing about your account, the conversation or whose place it is. OpenFreeMap
[says](https://openfreemap.org/privacy/) that its access logs hold neither
addresses nor what was asked for. Turn "Show street maps" off (Settings →
Automatic previews) and Samtal draws its own sketch and asks no one. Map areas
you have seen are kept in Samtal's private storage so they load faster, and are
deleted when you sign out.

### Addresses of your own place

When you are about to share your place, or look at your own live share, and
"Show street maps" is on, Samtal asks Android's address service for the street
address, to show it to you. That service belongs to your phone's maker or its
services provider (on most phones Google), may send your coordinates over the
internet, and follows its own privacy policy. Samtal doesn't send the address or
your battery level to anyone. "Copy map link" puts an OpenStreetMap link to that
spot on your clipboard; whoever opens it gives OpenStreetMap the spot.

### Single sign-on

If you sign in with single sign-on, or your homeserver asks you to confirm a
device sign-out in the browser, Samtal opens your homeserver's page in a browser
Custom Tab. That page and any identity provider it sends you to are outside
Samtal; your browser's own privacy policy applies.

### Push notifications

Pushes reach your phone through a UnifiedPush distributor app that you install
(for example ntfy) or, where none is installed, through Google Play services.
You can choose in Settings → Notifications, or turn push off: with "Background
sync only", Samtal asks your homeserver itself about every 15 minutes.

With Google Play services:

- Google Play services give Samtal a token for your phone. Samtal registers it as a
  pusher on your homeserver, with the public key that pushes are encrypted for.
- Your homeserver sends the room ID, the event ID and your unread count to
  Samtal's push gateway, a small program run by Samtal's maintainer on Cloudflare
  (`push-gateway/` in the source code). It encrypts the two IDs for your phone,
  hands them to Google's push server and forgets them. It stores nothing, and
  logs only that a push failed, not whose.
- Google can tell that this phone has Samtal and when a push arrives, but can't
  read the push. The message itself is never in it: Samtal fetches it from your
  homeserver and decrypts it on the phone.
- Versions of Samtal built by others only offer this with a gateway of their own.

With a UnifiedPush distributor:

- Your distributor gives Samtal an endpoint URL. Samtal asks the push server behind
  that URL whether it is a Matrix gateway (`GET /_matrix/push/v1/notify`). If
  it is not, Samtal uses the public UnifiedPush gateway
  `https://matrix.gateway.unifiedpush.org`.
- Samtal registers a pusher on your homeserver with that gateway URL, your
  endpoint, the app name "Samtal", the device name "Samtal on <phone model>" and
  your language.
- Pushes use the `event_id_only` format: your homeserver sends only the room ID,
  the event ID and your unread count through the gateway and your
  distributor's push server, never message content or sender names. Samtal then
  fetches the message from your homeserver itself.
- With several accounts, each has an endpoint of its own, registered with its
  own homeserver. The push server can see that they belong to
  the same phone; the homeservers aren't told of each other.

### Searching messages

Search looks through the text of your messages on the device itself: Samtal keeps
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
  transport discovery, or `rtc_foci` in its `.well-known`). Samtal asks your
  homeserver for an OpenID token and gives it to that server's authorisation
  service (lk-jwt-service) to get a call token; the LiveKit server then relays
  the call's audio and video, which is end-to-end encrypted between
  participants. Whoever runs that server sees who is in a call, when, and
  network metadata such as your IP address.
- The library is native code, not a web page: it does not load a web app,
  remote configuration or remote assets, and it sends no analytics or crash
  reports. It can hand call statistics to the app that uses it; Samtal doesn't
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
messages are encrypted between Samtal and the bridge. The bridge reads them and
passes them on, and that network's own policy applies there. Samtal marks such
conversations and says so in their details.

### Links and files you open

Tapping a link opens it in your browser. Opening an attachment hands a
read-only copy to the app you pick. Those apps have their own policies.

## What stays on your device

- **Matrix data.** The Matrix SDK keeps its databases (rooms, messages, your
  encryption keys) in Samtal's private app storage. Their contents are
  encrypted with a random key that is itself encrypted by an AES-GCM key held
  in Android Keystore. Table and entry names stay readable, and one of them
  in the encryption database contains your own Matrix ID.
- **Your session.** Your access token, user ID, device ID and homeserver are
  saved encrypted with the same Keystore key, so Samtal can reopen your account
  after a restart.
- **Drafts and the widget.** Text you haven't sent, and the conversations last
  shown on Samtal's home screen widget (names and newest messages), are saved
  encrypted the same way. Anyone who sees your home screen can read the widget;
  Samtal shows nothing there unless you add it. Which threads have replies you
  haven't read (IDs and times, no text) is saved encrypted, too.
- **Reminders and scheduled messages.** A reminder keeps a copy of its message,
  and a scheduled message its text and attachments, in Samtal's private app
  storage until the time comes. With Undo send on, every message waits there
  for the seconds you chose. None of it is sent to a server early.
- **Quiet hours.** The hours and days you set for each account, and the people
  and groups that may still alert you then, are kept on this phone only.
- **Nudges.** Samtal finds questions left open in the conversation list on this
  phone and tells no server. It keeps which nudges you dismissed (the
  conversation and the time of its message), here only.
- **Media cache.** Media you open is cached, decrypted, in Samtal's private cache
  folder so it can be shown and handed to viewer apps.
- **Preferences.** Theme, sounds, link previews, recent emoji, the push
  endpoint and gateway, and which notifications were already shown. How Samtal
  looks and behaves, such as the theme, Undo send and whether nudges show, is
  one setting for all accounts on this phone.
- **Several accounts.** Samtal keeps a list of your accounts (Matrix ID, name and
  picture address) and each one's data apart. All accounts in one list are put
  together on this phone; no homeserver learns of your other accounts from it.
- **App lock.** Whether Samtal asks for your fingerprint, face or screen lock,
  what notifications may say, and which conversations you locked are kept only
  on this device. The app lock is for all of Samtal; a conversation is locked for
  the account you locked it in. Android checks your fingerprint or face and
  only tells Samtal
  whether it was you. The lock keeps people who hold your unlocked phone out of
  Samtal's screens; it adds no encryption, whoever knows your phone's screen lock
  can open Samtal, and your other devices aren't locked. While it is on the
  widget shows no conversations. Calls still ring and can be answered.
- **Rows in your contacts.** Only while Settings → "Show Samtal in your
  contacts" is on (it is off at first): for each contact with a Matrix ID, Samtal
  keeps an entry of its own in your phone's contacts, with that Matrix ID, the
  contact's name and the words "Message on Samtal". The entries belong to an
  account named "Samtal" in your phone's settings, which holds no password and
  doesn't say who you are. Other apps that may read your contacts can read them,
  and so learn that you have Samtal and which contacts have a Matrix ID; while
  Samtal has access to contacts, Android shows them that account too.
- **No backups.** Samtal sets `android:allowBackup="false"`, so Android does not
  copy any of this into cloud or device-transfer backups. Rows in your contacts
  are in the phone's contacts, not in Samtal; how a backup of those treats them
  is up to your phone.
- **Sign out** deletes the Matrix database, the media cache, the saved session,
  drafts, reminders, scheduled messages, quiet hours, dismissed nudges, what
  the widget showed, which conversations were locked, and the Keystore key.
  Another account on the same phone has its own of each of these and keeps
  them. Signing out of the last account also removes Samtal's rows from your
  contacts, and turns that switch off. Uninstalling Samtal deletes everything,
  those rows included.

Your recovery key is shown to you once and is never stored by Samtal. You can
replace it with a new one; the old one then stops working. If you reset your
encryption identity, the key backup on your homeserver is deleted, and people
you share conversations with are told that your identity changed. Your account
password, if your homeserver asks for it, goes only to your homeserver.

## Permissions

- **Internet**: to talk to your homeserver and the servers above.
- **Camera** (asked when needed): to scan a sign-in QR code, for video calls,
  and to take photos and videos to attach.
- **Microphone** (asked when needed): for voice messages, videos you record and
  calls. Android
  also asks for it to transcribe a voice message, which records nothing.
- **Notifications**: to show messages and incoming calls.
- **Full-screen intent**: to show an incoming call over the lock screen.
- **Biometrics**: to ask for your fingerprint or face for the app lock, if you
  turn it on.

- **Location** (asked when needed): only when you choose One-time location or
  Real-time location among the attachments. Samtal asks Android for your position once, shows it to you, and
  sends it, encrypted like any message, only after you tap Send. "Approximate"
  works too. Opening a shared place hands it to your maps app.
  With Real-time location, Samtal keeps sending where you are for the time you
  pick (an hour, the rest of the day, or a time of your own), also while it is closed, behind a notification that can stop it. The places are encrypted; that you share, since when and for how
  long is not, so your homeserver sees it. Sharing ends when you stop it, when
  the time is up or when you sign out.

Samtal does not ask for storage or phone-state access. To send a contact you
pick one in your phone's own contacts list, and Samtal gets that one name and
number.

**Contacts** are only read if you tap "Find people in your contacts" in New
chat or "Show their name from your contacts" on someone's card, or turn on
"Show Samtal in your contacts" in Settings, and allow it.
Samtal then looks for contacts that have a Matrix address, to list them there,
to show in someone's card that you know them, and to tell Android which
contact a notification is from, so that Do Not Disturb can let them through.
What it finds isn't sent to your homeserver or anyone else, and with the
switch off it stays in memory on your phone and isn't stored.

If you use iMessage through Beeper, Samtal also looks at the phone numbers and
email addresses in your contacts, to show the people there by the names and
pictures you gave them. These names appear in Samtal and its notifications,
Home Screen widget and shortcuts, and are kept on the phone with a reminder you
set or a message you hold back. A mention still has the name iMessage gives.
They aren't sent anywhere unless you turn on the next setting.

**Contact names on your other devices** (Beeper accounts; off until you turn it
on under Settings → Chat & messaging) is for a phone that doesn't have your
contacts. Samtal then uploads to your homeserver, in your account data, the
phone numbers and email addresses of people in your iMessage chats, each with the
name your contacts have for it: no other contacts, no pictures. The list is
encrypted on this phone with a key made from your key backup's key, which your
verified devices and your recovery key give and your homeserver never has. You
type the recovery key once; Samtal keeps only the key made for this list,
sealed by the Android Keystore. Your homeserver sees that the list exists, when
it changes and its approximate size. Turning the setting off replaces the list
with an empty one; copies your server keeps in backups stay encrypted there.
Signing out leaves the list on the server: turn the setting off first to remove
it. Anyone who gets your recovery key can read it, as they can your messages.

Samtal only writes to your contacts while "Show Samtal in your contacts" is on, and
asks for that access when you turn it on. It then adds the rows described under
"What stays on your device" and joins each to the contact it is for. Android's
permission would allow changing every contact; Samtal changes nothing in yours.
It looks again whenever you open it, and when Android asks it to sync contacts: a
row goes once its contact has no Matrix ID any more. Turning the switch off removes
all of them. If you take the access back, the rows go the next time Samtal runs.

"Add to contacts" needs no permission: it
opens your contacts app with the person's name and address filled in, and you
save them there.

A photo you choose as a chat's wallpaper is copied into Samtal on this phone and
isn't sent anywhere. Which color or drawn wallpaper you chose is kept in your
account on your homeserver, so that your other devices show it. A GIF or sticker
from your keyboard's own search comes from your keyboard, under its maker's
privacy policy, and goes out as a picture like any other.

## Samtal in the browser

The web version at `https://hanthor.github.io/samtal/` is a trial. What is said
above about your homeserver, messages, media and calls is true of it too; what
needs Android, such as contacts, push and translation, it doesn't have.

- **Where it comes from.** GitHub Pages serves the site, fonts included, so
  GitHub sees your IP address and which browser you use when it loads. GitHub
  doesn't see your account or messages. The site asks nobody else for its files,
  and has no analytics or cookies.
- **What stays in the browser.** Your sign-in, encryption keys and messages are
  kept in this browser's storage for the site until you sign out, and choices
  such as the theme until you clear the site's data. Samtal doesn't lock or encrypt them, so anyone who can
  use your browser's profile can read them: don't stay signed in on a shared
  computer.
- **Microphone, camera, screen and notifications** are used only after the
  browser has asked you.

## Children

Samtal is a general-purpose messenger and is not directed at children.

## Changes and contact

Changes to this policy are made in the open in the Samtal repository and ship
with the app. Questions or concerns: open an issue at
https://github.com/hanthor/samtal/issues
