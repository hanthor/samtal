# Architecture

A single page in TypeScript, built by Vite for Firefox 123 (`vite.config.ts`). There is no UI framework: a phone this
small needs one list, one header and three soft keys (`src/ui.ts`).

| Files | Do |
| --- | --- |
| `src/boot.ts`, `src/peek.ts` | The first screen, and what has arrived since it was saved. Loads without the SDK |
| `src/main.ts` | The app's screens |
| `src/vault.ts`, `src/snapshot.ts`, `src/saver.ts` | The encrypted store, and the saved chats in it |
| `src/outbox.ts`, `src/queue.ts`, `src/sending.ts` | Messages written and not yet sent |
| `src/matrix.ts` | Sign-in, sync, encryption keys, startup |
| `src/chats.ts`, `src/inbox.ts`, `src/recency.ts` | What a room shows, which list it is in, its place |
| `src/rules/` | Behaviour shared with Samtal for Android, checked against `../spec` |
| `src/verify.ts` | Emoji verification |
| `src/actions.ts`, `src/message-ui.ts`, `src/rules/features.ts` | Message actions, their screens, what a network allows |
| `src/contacts.ts`, `src/rules/contacts.ts` | Names for iMessage contacts |
| `src/links.ts` | A message's web addresses, and opening one with KaiOS's `view` activity |
| `src/media.ts`, `src/player.ts` | Photos, stickers, recordings |
| `src/attach.ts`, `src/photo.ts`, `src/outgoing.ts` | Adding photos to a chat |
| `src/record.ts` | Recording voice messages |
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

**Sharing.** The manifest registers a `share` activity for `image/*` and `url`. KaiOS hands it to the worker as a
system message (`public/share-sw.js`), which puts what was shared into Cache Storage, unencrypted, and opens the app or
brings it forward. The page takes it out at once (`src/share.ts`), asks which chat, and for a photo shows it before
sending. What nobody takes within 10 minutes is dropped at the next look, and signing out drops it. Written from
[kaios.dev's notes](https://kaios.dev/2023/02/web-activities-on-kaios) on KaiOS 3; **untried on a phone**.

## The manifest

`public/manifest.webmanifest` (with a copy in `manifest.en-US.webmanifest`) declares a **privileged** app with
`"core": true` and the origin `samtal`. It registers the `share` activity, which needs no permission; neither do the
file picker and the `view` activity. Its permissions:

| Permission | For |
| --- | --- |
| `desktop-notification` | New messages |
| `audio-capture` | Calls and voice messages |
| `video-capture` | Calls |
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

- **The first screen is its own small bundle** (`src/boot.ts`, about 25 KB with its styles). It draws the saved chats,
  opens them and takes typing, then loads `matrix-js-sdk` and the encryption. When the account has loaded, the app takes
  over where the person is, with what they typed and its cursor.
- **What has arrived is asked for at once** (`src/peek.ts`): one `/sync` from the saved token, with a small filter.
  Unencrypted messages show at once; encrypted ones as "New message, opening…" until the encryption has loaded, which is
  long before the rooms have. It only reads. The token is one the SDK has finished with, so nothing the SDK still needs
  is taken from the server. Chats below the 200 saved ones aren't shown this way.
- **Three requests are no longer waited for** once the account has been loaded before: `/versions` and the filter are
  remembered, and the push rules come with the saved account data. Capabilities and the call transports are asked for
  after loading. All are refreshed then. The SDK has no options for this, so `defer` in `src/matrix.ts` wraps
  `getOrCreateFilter`, `getPushRules`, `http.authedRequest` and two private services: check it when upgrading the SDK.
  The SDK asks for a TURN server only for legacy calls, which are off.
- **Keys get a turn.** The SDK handles every room in one run of microtasks, so a key press waited for all of them.
  `src/matrix.ts` wraps `SyncApi.injectRoomEvents` to yield every 100 ms. Reading the saved store and loading the SDK's
  code still block, in shorter stretches.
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

### Measured

`e2e/perf.mjs`: a local Synapse with 2400 chats, Firefox 123 given 0.15 of a desktop processor, 1 s added to every
request, a restart of a signed-in app, the median of three. The same hour for both builds, on a shared computer (times
moved by about a quarter with its load).

| After a cold start | Before | After |
| --- | --- | --- |
| Chat names on screen | 3.1 s | 1.5 s |
| A recent message readable in its chat | 44 s | 1.7 s |
| The message box takes typing | 38 s | 1.7 s |
| A message that arrived while closed is readable | 46 s | 13 s |
| The account has loaded | 38 s | 39 s |
| What was typed at once has arrived at the server | 53 s | 53 s |

Loading and sending are no faster. In both, one stretch of about 5 s blocks the keys while the saved rooms are read and
made; after the change it falls while someone may already be typing, and their keys wait for it. With 0.5 of a processor
(measured before the last two tuning changes): readable and typeable 9 s and 7.5 s before, 1.2 s after; loaded 7.5 s
and 7.2 s.

On the phone, before this work, IndexedDB and encryption took about 9 s to open, the requests before the first sync
about 6 s, and the rooms about 35 s. The times after it have not been taken on a phone.

### Only the recent chats are made

Every launch used to turn every saved room into an SDK room. `src/window.ts` hands the SDK the 80 most recent chats of
the inbox and 40 of the archive; the rest stay as the saved data they were. The inbox's rules (tags, labels, done,
trash, snooze, spaces, replaced rooms) are applied to that data first, so what the inbox leaves out takes no place. A
room is made when something needs it:

- the end of the list is reached, or marks change which chats come first;
- a sync brings anything for it, and the saved data goes in before what is new;
- it is opened from search or a notification, or a message waits to be sent in it.

A list shows no chat older than one that hasn't been made, so its order has no holes. Rooms made later are made as the
saved ones are at a launch: the encryption sets them up and isn't told of their members again, and nothing in them
notifies or rings. The SDK's store keeps every room whether it was made or not.

**Find a chat** searches names in the made rooms and in the saved data of the others, so it finds every joined chat in
the inbox and the archive. It does not search messages, and it does not find what the inbox hides (trashed, snoozed or
hidden by a label), invitations, or a group without a name by a member that the saved data doesn't name.

The first launch after signing in still downloads and makes every room, and reading the store still reads all of it.
`localStorage` `samtal.window` sets another size, for tests.

With 2400 chats, on the same footing as the table above (a separate run, so compare within each table):

| After a cold start | All rooms made | Recent ones only |
| --- | --- | --- |
| The account has loaded | 45 s | 11 s |
| A message that arrived while closed is readable | 15 s | 9 s |
| What was typed at once has arrived at the server | 60 s | 19 s |
| Longest stretch that keys wait | 5.3 s | 1.0 s |

### Why not sliding sync

Beeper advertises simplified sliding sync but leaves every bridged chat out of it, without saying so (SYN-1). A user
with a token counted 753 rooms through `/sync` and 4 through sliding sync, and Beeper's support said that third-party
clients need `/sync` ([matui#39](https://github.com/pkulak/matui/issues/39), November 2026). Not tried here against
Beeper. To ask the server again, compare the room count of `/_matrix/client/v3/joined_rooms` with a sliding sync
list's `count`.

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

The phone's own contacts win. The maps are held in memory, but names that are on screen reach the saved chats and the
push worker's list of chat names, both encrypted ([below](#what-is-kept-on-the-phone)), and the phone's notifications.

## What is kept on the phone

| What | Where | Encrypted at rest |
| --- | --- | --- |
| Titles of 200 chats and their last line; 20 messages of each of the 20 most recent, decrypted, cut at 2000 characters | IndexedDB `samtal.instant` | By the app |
| Messages waiting to be sent, and the photos and recordings among them | IndexedDB `samtal.instant` | By the app |
| Drafts: what is typed and not sent | IndexedDB `samtal.instant` | By the app |
| Chat names for push | Cache Storage | By the app |
| Access token, and when each chat last had a message (with room IDs) | `localStorage`, Cache Storage | No |
| Rooms, state, and events as the server sent them (encrypted messages stay encrypted) | IndexedDB, the SDK's | No |
| Encryption keys | IndexedDB, the SDK's | No (no pickle key is set) |

**What the app's encryption is worth.** The key is AES-GCM, made by WebCrypto as non-extractable and stored in the same
IndexedDB. No script can read the key's bytes, and names and messages don't lie in the files as readable text. It does
not protect against much else:

- Any script that runs on this origin can use the key and read everything.
- Whoever can copy the phone's storage (root, or a forensic image) has the key with the data. Gecko's files hold the
  key's bytes; non-extractable is a rule of the API, not of the disk.
- The phone asks for nothing before showing the saved messages. Whoever holds it unlocked can read them at once, also
  with no network, and after the account has signed this device out elsewhere until the app next hears from the server.

Drafts are written half a second after typing, and at once on leaving the chat or when the app is put away (`src/drafts.ts`). A message being
edited isn't kept as a draft.

The saved chats are written when the app is put away, when a message is deleted, and otherwise from 20 s after loading,
so that a launch's sending comes first. If KaiOS kills the app sooner, the next launch shows the earlier ones.

Signing out deletes the store and its key, and so does the server ending the session once the app learns of it. A
message deleted while the app runs leaves the saved chats within a moment; one deleted while it is closed, at the next
launch. Disappearing-message timers are not applied to what is saved. Before this, the saved list held names, contact
names among them, in the clear in `localStorage`; it is removed at the first launch.

## Sending

A new message or reply is written to the outbox before it is sent (`src/outbox.ts`). Edits, reactions, deletions and
forwarding are not queued; they need the account loaded.

- It is sent only after a live `/sync`, never on the strength of the saved state.
- A chat that is or was encrypted gets it encrypted or not at all. For one written before loading, into a chat that
  seems unencrypted, the server is asked first whether it is.
- Each has one transaction ID for life, so a send that a restart interrupted is tried again with the same ID and the
  server answers with the event it already has. Servers forget IDs; after 30 minutes the app doesn't retry by itself but
  says the message may already have been sent.
- Order is kept within a chat. Offline, it waits; refused, it stays with the reason until sent again or deleted.
- "Cancel send" is offered until it is on its way. After a failed attempt it reads "Stop trying": the server may have it.
- A chat that the app hasn't got yet right after a launch is asked about, not taken to be one that was left.

### Photos

The phone's own picker (a file input) gives the file. It is drawn again at 1600 pixels a side at most and saved as JPEG,
which keeps the picture the right way up and leaves out the EXIF data (`src/photo.ts`). A bridge's `com.beeper.room_features`
limits on type, size and dimensions hold.

The bytes are kept sealed beside the outbox until the server has the message. The file is uploaded first, encrypted
where the chat is, and the address is written down before the message is sent, so a retry names the same file. Uploads
go one at a time and hold up only their own chat. One can be cancelled until the message itself is on its way. A file
uploaded in the clear for a chat that has since turned encryption on is uploaded again, encrypted. A restart during an
upload uploads again, which can leave an unused file on the server.

### Voice messages

Recorded with `MediaRecorder`, as Ogg Opus where the phone can, and sent as Samtal for Android sends them: `m.audio` with
MSC3245's `org.matrix.msc3245.voice` and MSC3246's duration and waveform (at most 100 steps of 0 to 1024). The loudness
is noted while recording, as decoding the file afterwards would be slow. A recording is at most 5 minutes, or the
network's `max_duration`, and stops for review when the app is put away. Another screen taking over, such as a call,
drops it and lets the microphone go. It goes through the outbox as a photo does.

## Staying open

A launch costs far more than staying open. Under KaiOS (`navigator.b2g`), Back on the chat list is taken by the app
and says "End goes home", and Options → Close Samtal closes it. KaiOS offers a page no way to hide itself, so Back
can't do that. **Only a phone can show** whether Back really stays, whether End leaves the app running or closes it on
the Flip 4, how soon KaiOS kills a hidden app for memory, whether it keeps syncing, and what that does to the battery.

## Moving the SDK to a worker

Not done. It would keep the keys and the screen responsive through loading, but not make loading shorter. It takes:

- A dedicated worker owning the client, sync, crypto (the WebAssembly and both IndexedDB stores work there) and the
  outbox, with a message protocol for every screen: list rows, timelines, actions, media, verification, contacts.
- `main.ts`, `message-ui.ts`, `call*.ts`, `notify.ts` and `push.ts` rewritten against plain data, not SDK objects. This
  is most of the app.
- Replacements for what a worker lacks: `localStorage` (the SDK's store, the session), `document.visibilitychange`,
  `Notification` click handling, `navigator.b2g` contacts, and WebRTC, so calls stay on the page and need the SDK's
  to-device and room-state traffic carried across.
- A check on the phone that KaiOS 4 allows WebAssembly in a worker under its CSP.

A SharedWorker or the service worker won't do: the first isn't known to help here, and KaiOS ends the second after 30 s.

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
