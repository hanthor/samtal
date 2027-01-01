# Architecture

A single page in TypeScript, built by Vite for Firefox 123 (`vite.config.ts`). There is no UI framework: a phone this
small needs one list, one header and three soft keys (`src/ui.ts`).

| Files | Do |
| --- | --- |
| `src/main.ts` | Screens |
| `src/matrix.ts` | Sign-in, sync, encryption keys, startup |
| `src/chats.ts`, `src/inbox.ts`, `src/recency.ts`, `src/snapshot.ts` | What a room shows, which list it is in, its place, the saved list |
| `src/rules/` | Behaviour shared with Samtal for Android, checked against `../spec` |
| `src/verify.ts` | Emoji verification |
| `src/actions.ts`, `src/message-ui.ts`, `src/rules/features.ts` | Message actions, their screens, what a network allows |
| `src/contacts.ts`, `src/rules/contacts.ts` | Names for iMessage contacts |
| `src/media.ts`, `src/player.ts` | Photos, stickers, recordings |
| `src/notify.ts`, `src/push.ts`, `public/push-sw.js`, `public/sw.js` | Notifications, push, the service worker |
| `src/call*.ts`, `public/call-worklet.js` | Calls |

## The service worker

`public/sw.js` does two things that the page can't.

**WebAssembly.** KaiOS 4 serves app pages with a Content-Security-Policy whose `script-src` blocks WebAssembly, which the
crypto library needs. The worker intercepts the app's own page loads (navigations only) and adds `'wasm-unsafe-eval'`,
nothing else, to that policy. The first load of the installed app isn't yet served through the worker, so
`src/boot-sw.ts` registers it and reloads once. This happens only on a `.localhost` host, which is where KaiOS serves a
packaged app.

**The closed app.** It imports `push-sw.js`, which handles pushes, call alarms and dropped subscriptions
([push.md](push.md)), and it brings the app forward when a notification is tapped.

## The manifest

`public/manifest.webmanifest` (with a copy in `manifest.en-US.webmanifest`) declares a **privileged** app with
`"core": true` and the origin `samtal`. Its permissions:

| Permission | For |
| --- | --- |
| `desktop-notification` | New messages |
| `audio-capture`, `video-capture` | Calls |
| `audio-channel-telephony` | The earpiece |
| `audio-channel-ringer` | Ringing |
| `push` | Messages and calls while closed |
| `alarms` | Showing an incoming call over other apps |
| `contacts` (read only) | Names for iMessage contacts |

`core` is reported to be needed for the earpiece
([signal4kaios](https://github.com/ambercaravalho/signal4kaios/blob/main/docs/development.md)); that is unchecked here.

## Startup

On an account with about 2400 rooms, startup on the phone took 55 s before the work below. Sync itself was under 1 s of
that; most of the time was per-room processing. So the app avoids doing things for every room at launch:

- **The last list shows at once.** Up to 40 rows are kept in `localStorage` (`src/snapshot.ts`) and drawn while the
  account loads. The text of an encrypted message is not kept. A chat chosen from this list opens when loading ends.
- **Three events a chat** on the first sync (`initialSyncLimit`), with members lazily loaded, and no presence or typing.
  An opened chat loads more.
- **Nothing is decrypted while loading.** Screens decrypt what they draw.
- **The encryption isn't told of saved members again.** When the account loads from the saved store, the crypto layer's
  room-state and membership listeners are detached until the first sync. Told again, it would drop the key of every room
  somebody has ever left and look up everyone in every other.
- **MatrixRTC and VoIP are off.** `disableVoip` stops the SDK asking for a TURN server and watching every room for legacy
  calls, and `client.matrixRTC.start` is replaced by a no-op so that it doesn't make a call session for every room. The
  app watches the timeline for ring events itself, and makes the one session it needs when a call starts or rings. The
  media code (`livekit-client`) is only loaded then.
- **The SDK's log is cut to warnings and errors.**
- **Redraws are throttled** by what the last one cost, between 0.2 and 2 s.

The price of the saved list is that a chat's name, and the text of unencrypted messages, are stored in the clear.

Measurements, against a local server with 2800 chats on a desktop: the first sign-in's list went from 8.2 s to 4.3 s, a
later launch from 5.1 s to 3.0 s with names on screen after 0.2 s, and drawing the list from 52 ms to 22 ms. On the
phone, the first launch after this work took roughly 70 s with no saved list; a second launch has not been timed.

Sliding sync is not used: Beeper's leaves out every bridged chat (SYN-1).

## Deletions in newer rooms

From room version 11 on, a redaction names the deleted event in its content. The SDK looks beside it, where a server only
"should" repeat it, and Spindle doesn't, so deleted messages and reactions would stay. `src/matrix.ts` wraps the SDK's
event mapper to copy the ID across.

## Contact names

The Matrix ID of an iMessage person on Beeper is made of their phone number or email address (`contactAddress`). Names
for those addresses come from two places:

- **The phone's contacts**, through the KaiOS contacts service, for a privileged app with the `contacts` permission.
  Read once, when someone it could name is first shown. Written from the service's published definition; **untried**.
- **Account data** `dev.send.contact_names`, which Android writes if its user turns sharing on. It is encrypted with a key
  derived from the key backup's private key, so the server can't read it. The format is in
  [`../../spec/requirements.md`](../../spec/requirements.md).

The phone's own contacts win. The maps are held in memory, but names that are on screen reach the saved chat list
(`localStorage`) and the push worker's list of chat names (Cache Storage), both in the clear.

## Inbox rules

`src/inbox.ts` applies the Android app's rules (`ConversationListManagement.kt`, `RoomMarks.kt`, `MovedRooms.kt`,
`Snooze.kt`).

Left out of both lists:

- rooms not joined, and spaces;
- trashed chats (`dev.send.trash`);
- snoozed chats (`dev.send.chats`), until the time is up or, unless kept, a newer message arrives;
- chats with a hidden label (`dev.send.labels`);
- direct chats with a blocked person, on Matrix or a bridge;
- a closed room whose successor is joined. The successor must name it back and be no less private.

Archived: `m.lowpriority`, and on a Beeper account a `com.beeper.inbox.done` marker at least as new as the last message.
Pinned: `m.favourite`, unless done.

**Order** is by the newest message or call (`src/recency.ts`). Reactions, edits, membership and other state move the SDK's
own room time, which brought done chats back and moved chats up. Where none of a chat's three events is a message, the
server is asked for one: 30 events, 4 chats at a time, at most 200 chats a launch. The times are kept in `localStorage`.

## Verification

Others don't send media keys to, and older messages can't be read by, a device that isn't verified. After sign-in the
app offers:

- **Compare emojis** (`src/verify.ts`). The app requests verification from the account's other devices, runs SAS
  (`m.sas.v1`) once one accepts, shows the emojis (or numbers), and then waits up to 30 s for the other device to send the
  key-backup key, so that older messages open.
- **Recovery key or passphrase** (`unlock` in `src/matrix.ts`): unlocks secret storage, signs the device and turns on key
  backup. This works on the phone.
- **Skip for now.** Options → Verify this phone does it later.

The app starts verification; it doesn't answer a request that another device starts.
