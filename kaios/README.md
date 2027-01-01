# Samtal for KaiOS 4 (a prototype)

A small Matrix and Beeper client for a flip phone with a 240×320 screen and no touch, such as the TCL Flip 4 5G. It is a
web app on [matrix-js-sdk](https://github.com/matrix-org/matrix-js-sdk), with the SDK's Rust encryption as WebAssembly.

**It has not run on a KaiOS phone, or signed in to Beeper.** It has been driven in Chromium and in Firefox 123 (the engine line of KaiOS 4) at 240×320 against a
local Synapse: password sign-in, recovery key, encrypted messages both ways, a restart, and a made-up bridged room.

## Run it

```sh
npm ci
npm run build     # the site is in dist/
npm run dev       # or try it on a computer: F1 and F2 are the soft keys
```

## Test it

CI (`.github/workflows/kaios.yml`) runs the build in Firefox 123 against a throwaway Synapse and a throwaway
[Spindle](https://github.com/tuna-os/spindle). The same here, with Docker (`spindle` or `synapse`):

```sh
npx playwright-core install --with-deps firefox   # once; Ubuntu 22.04 or older
npm run build && e2e/server.sh synapse && npm run e2e && e2e/server.sh stop
```

To use it on a phone, serve `dist/` over HTTPS on a host of its own and open it in the phone's browser. Keys and the
session are stored for the whole host, so every page on the same host can read them.

| Key | Does |
| --- | --- |
| Up, Down | Move between chats, messages and fields; scroll through a long message |
| A letter or digit | In a chat, starts typing from wherever the focus is |
| OK | Open, send, or the action named above it |
| Soft keys | The actions named above them |
| Left soft key or OK on a message | **Actions**: React, Reply, Edit, Copy text, Forward, Delete, Details, as far as the chat allows (on a photo or voice message OK views or plays it) |
| 1–9 | Choose in that menu, and among the reactions (0 or the right soft key for more) |
| Back | One level up |

On a message with a photo, OK shows it full screen. On a voice message or recording, OK plays and pauses it; it stops
when the chat is left. A file over 12 MB isn't opened. Video and other files only say what they are, and nothing can be
sent but text, reactions, and a forwarded message. Which audio formats the phone plays is unchecked there; Firefox 123 plays the Ogg Opus of a voice message.

While a reply or an edit is being written, the left soft key (and Back) cancels it. A bridged chat offers what its
network says it can do (`com.beeper.room_features`). Send again is offered for a message that wasn't sent.

### Names of iMessage contacts

A person on iMessage is known by a number or an email address. The name comes from the phone's own contacts, if KaiOS
lets the app read them (permission `contacts`, read only), and else from the list Samtal for Android uploads, encrypted,
when **Share contact names** is turned on there (BRG-10 in [`../spec`](../spec)). The app needs the account's backup key
to read it: the recovery key, or a verification that passes it on. **The phone's contacts are untried:** the calls
follow KaiOS's published interfaces, not a phone. A number saved without its country code matches nothing.

The list is ordered by each chat's last message or call, pinned chats first; reactions, members and state don't move a
chat. Where none of a chat's kept events is a message, the server is asked for the last one.

### Starting up

The list of the last launch (chat names, and the text only of messages that weren't encrypted) is kept and shown at once,
while the account loads behind it. So that loading costs less, the first sync brings three events of each chat, nothing
is decrypted until a screen draws it, the SDK's call machinery is off and its log is cut to warnings.

Against a local server with 2800 chats, on a desktop (a phone is many times slower): the first sign-in's list went from
8.2 s to 4.3 s, a later launch from 5.1 s to 3.0 s with names on screen after 0.2 s, and drawing the list from 52 ms to
22 ms.

### Calls

Voice and video calls over MatrixRTC and LiveKit, end-to-end encrypted in encrypted chats, in the formats that Samtal
for Android and Element Call use. In a chat, the right soft key is **Call** (a chat on a bridge can't be called: its
people never hear a Matrix call), and the phone's green key places a voice call. A call is heard in the earpiece, video
on the loudspeaker; the left soft key switches. A running app, in front or behind, rings with an Answer screen; a closed
one is only rung by a push (see [Push](#push-for-a-closed-app)). Calls need a verified device, or the others can't hear
it.

**Not tried on a phone.** Whether KaiOS lets the app use the microphone, rewrite frames (`RTCRtpScriptTransform`, which
encryption needs) and play in the earpiece is what the call test answers: **Options → Test calls on this phone**, or as
an app of its own, `./calltest-zip.sh` after a build. The manifest makes the app a core one, which is reported to be
needed for the earpiece ([signal4kaios](https://github.com/ambercaravalho/signal4kaios/blob/main/docs/development.md)).

The call tests need podman. Everything runs in one pod, so no port of the computer is taken:

```sh
npm run build && e2e/calls.sh
```

With `PEER=<checkout>` they also call with [matrix-rust-rtc](https://github.com/element-hq/matrix-rust-rtc), the core
that Samtal for Android runs, at the version `../dev/rtc-core/source.sh` names. The checkout needs its wasm bindings
built (`web/pkg/browser`) and `npm install` in `web/demo`.

## Shared requirements

`npm run spec` runs the vectors of [`../spec`](../spec) against `src/rules/`.

| Requirement | Here |
| --- | --- |
| SRV-1, BPR-1, SYN-1 | Done |
| BPR-2 (Beeper's emailed code) | Done against the vectors. Unchecked whether `api.beeper.com` lets a web page call it |
| SRV-2 | Password only; no browser (SSO) sign-in |
| SRV-3 | The session survives a restart. A browser can't keep the token encrypted |
| E2E-1, E2E-3 | Done with the recovery key or passphrase. No verification from another device |
| E2E-2 | Done |
| BRG-1, BRG-2, BRG-3 | Network name, contact name and bot left out. No network pictures |
| BRG-6, BRG-7 | Done, but no link previews; view-once and unfetched media only say what they are |
| BRG-9 | Photos, stickers and voice messages that Beeper's bridges encrypt open. Checked against the Android tests' samples, not against Beeper |
| BPR-5 | Low priority chats and, on Beeper, done ones are listed apart; the app can't archive yet. Left out altogether, as in the Android app: trashed, snoozed, blocked, hidden by a label, spaces and rooms that moved |
| LBL-1 | Hidden labels are left out; labels aren't shown or edited |
| MSG-1 | Replies, reactions, edits, deletions, copying, forwarding and details; read receipts. No typing notices, pins or read-by list |
| MSG-4, BPR-6 | The actions and reactions a network doesn't support aren't offered, and its text length limit holds |
| BRG-5, BRG-10 | Done as above for iMessage; the phone's contacts are unchecked |
| MSG-2, MSG-3, BRG-4, BRG-8, BPR-3, BPR-4 | Not yet |
| NTF-1 | A chat muted on its network or by a label stays quiet, and so does one the account's push rules mute |
| NTF-2, NTF-3 | While the app runs, in front or behind: the person or group, and the message. A tap opens the chat; reading it takes the notification away. No Reply or Mark as read. Closed: see Push below |
| NTF-4 to NTF-6 | Not yet. Notifications can only be turned off, in Options |

Whether KaiOS keeps a hidden app syncing, how it shows the notification and whether a tap brings the app forward are
unchecked on a phone.

## Push, for a closed app

    homeserver ──IDs──▶ ../push-gateway ──IDs, encrypted──▶ KaiOS's or Mozilla's push service ──▶ sw.js on the phone

Build with `VITE_PUSH_GATEWAY=https://<gateway>/_matrix/push/v1/notify npm run build`; without it no pusher is
registered. The gateway has to be at least as new as this app: an older one only pushes to Google.

- A push holds the event's and the room's ID. `public/push-sw.js` shows the chat's name, kept on the phone by the app,
  and "New message": it can't decrypt. A muted chat stays quiet.
- A call rings: a notification that stays, and on KaiOS an attention window (through an alarm). In an encrypted chat it
  is recognised from the call membership in the room's state, in chats of up to three members only. A group's encrypted
  call notifies as a message does. Opening a pushed call opens the chat: the Answer screen is not shown for a call that
  rang before the app started, and the green key joins it.
- A notification isn't taken away when the chat is read on another device.
- The worker asks the homeserver about the event, so the access token is also kept in Cache Storage until sign-out.

**Unchecked on a phone, and the doubt is KaiOS's push service.** Others report that it accepts pushes for sideloaded
apps and never delivers them ([signal4kaios v1.1.3](https://github.com/ambercaravalho/signal4kaios/releases/tag/v1.1.3),
[kaits on KaiOS 2.5](https://github.com/duakbas/kaits/blob/main/pushtest/README.md)); it answers 200 even to an unknown
endpoint. **Options → Push check** (also on the first screen) shows the push service's host, and with a gateway built in,
**Test push** sends one to this phone: "Pushes received" says whether it arrived.

`npm test` tries the worker alone; `e2e/push.mjs` runs homeserver, gateway, a made-up push service and the closed app:

```sh
npm run build && SERVER_NETWORK=host e2e/server.sh synapse && node e2e/push.mjs && e2e/server.sh stop
```

## Installing it as an app

`public/manifest.webmanifest` is there for that, untried. A store-bought phone is reported to refuse the root access
KaiOS's sideloading tool needs
([notes](https://github.com/joseph-ehler/flip-map/blob/main/research/kaios4-platform.md)), which leaves the KaiStore's test-device
route. Whether a packaged app may run WebAssembly there is unknown.
