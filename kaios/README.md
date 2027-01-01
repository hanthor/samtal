# Samtal for KaiOS 4 (a prototype)

A small Matrix and Beeper client for a flip phone with a 240×320 screen and no touch, such as the TCL Flip 4 5G. It is a
web app on [matrix-js-sdk](https://github.com/matrix-org/matrix-js-sdk), with the SDK's Rust encryption as WebAssembly.

It runs as a packaged app on a rooted TCL Flip 4 (T440W, build 7AC9), signed in to a Beeper account with about 2400
rooms, where recovery-key verification and encryption work. Much else has only been driven in Firefox 123 (the engine
line of KaiOS 4) at 240×320 against throwaway servers: see [what is untested on the phone](docs/phone.md#what-has-been-tried).

| Document | Covers |
| --- | --- |
| [docs/architecture.md](docs/architecture.md) | How it is built and why: the service worker, the manifest, startup, the inbox, verification |
| [docs/push.md](docs/push.md) | Notifications, Web Push for the closed app, the gateway |
| [docs/calls.md](docs/calls.md) | Voice and video calls, and the call test |
| [docs/testing.md](docs/testing.md) | Building and testing, with Docker or podman |
| [docs/phone.md](docs/phone.md) | Rooting, installing, what has been tried on hardware |

## Run it

```sh
npm ci
npm run build     # the app is in dist/
npm run dev       # or try it on a computer: F1 and F2 are the soft keys
```

`VITE_PUSH_GATEWAY=https://<gateway>/_matrix/push/v1/notify npm run build` adds push for the closed app
([docs/push.md](docs/push.md)). To put the build on a phone, see [docs/phone.md](docs/phone.md).

It can also be served over HTTPS from a host of its own and opened in a browser. Keys and the session are stored for the
whole host, so every page on the same host can read them.

## Features

- Sign in to Beeper with its emailed code, or to another Matrix server with a password.
- Verify the phone by comparing emojis with another device, or with the recovery key or passphrase.
- End-to-end encrypted chats, including older messages from key backup.
- An inbox and an archive, following the Android app's rules. Bridged chats show their network and delivery reports.
- Starting: the recent chats can be read, and answered, before the account has loaded. What is written waits on the
  phone, across restarts, and can be cancelled.
- What is typed and not sent is kept across restarts, and shows on the chat's row as "Draft:", with the time.
- Read and send text. Open photos and stickers, play voice messages and recordings.
- Send photos from the camera or gallery, made smaller and without their EXIF data.
- Record voice messages (MSC3245, Ogg Opus where the phone records it), listen before sending, and play recordings at
  1.5× or 2× and go back in them.
- Share photos and links into Samtal from the gallery and other apps, choosing the chat.
- Open a message's web links (http and https only), after showing the whole address.
- React, reply, edit, copy, forward, delete and see a message's details, as far as the chat's network allows.
- Names for iMessage contacts, from the phone's contacts or a list Samtal for Android shares, encrypted.
- The recent chats load at launch, older ones as the list is scrolled, and **Options → Find a chat** searches all of
  them by name.
- Notifications while the app runs, and by Web Push when it is closed.
- Voice and video calls over MatrixRTC.

## Keys

| Key | Does |
| --- | --- |
| Up, Down | Move between chats, messages and fields; scroll through a long message |
| A letter or digit | In a chat, starts typing from wherever the focus is |
| 1–9 | Choose in a message's menu, and among the reactions |
| OK (Enter, or the Flip 4's centre key) | The action named in the middle of the bottom bar |
| Soft keys | The actions named on the left and right |
| Back (also Backspace outside a text field with text in it) | One level up. On the chat list and the sign-in screen under KaiOS it goes to the home screen and leaves the app running. Holding it closes the app, which no app can prevent |
| Green | Voice call, in a chat that can be called; answers a ringing call |
| Red (End) | Ends a call; declines a ringing one. Elsewhere the first press is held with a notice, and a second within 3 s closes the app |

| Screen | Left soft key | OK | Right soft key |
| --- | --- | --- | --- |
| Chat list | Options | Open | |
| Chat, on a message waiting to be sent | Cancel send | Cancel send | Chats |
| Chat, on a message that wasn't sent | Delete | Send again | Chats or Call |
| Chat, in the message box | Add (photo, voice message, older messages), or Cancel while replying or editing | Send, or Save for an edit | Call, or Chats where the chat can't be called |
| Send photo | Cancel | Send | |
| Recording | Cancel | Send | Listen; then Play or Stop |
| Chat, on a message | Actions | Actions; View on a photo; Play or Pause on a recording | As above |
| Chat, on a recording | Left: 10 s back. Right: 1×, 1.5×, 2× (the D-pad's arrows) | | |
| Message actions | Back | Select | |
| Reactions | Back | Select | More (also 0) |
| Forward to | Back | Send | |
| Open link? | Back | Open | |
| Call type | Back | Select: voice or video | |
| Ringing | Decline | Answer | Ignore |
| In a call | Speaker or Earpiece | Mute or Unmute | End |
| Verify: compare emojis | Cancel | They match | Differ |
| Push check | Back | Test push | Renew |
| Couldn't start, or can't reach the server | Sign out | | Retry |
| Signed out from elsewhere | | Sign in | |

**Options** holds Archived chats, Notifications on or off, Verify this phone, Test calls on this phone, Sign out, Push
check and, under KaiOS, Close Samtal. Push check is also on the first screen, before signing in.

## What the screens show

The list is ordered by each chat's last message or call, pinned chats (📌) first; reactions, members and state don't
move a chat. 🔓 marks a chat that isn't encrypted, and a number the unread count. It draws 40 chats, then
**More chats…**.

A chat with one person on a bridge goes by their name, with the bridge's bot left out. A reply shows what it quotes,
reactions show with their counts, and an edited message says so.

## Message actions

With the focus on a message, the left soft key (or OK, except on a photo or recording) opens a numbered menu:

| Action | Offered |
| --- | --- |
| Send again | For a message that wasn't sent |
| React | A grid of nine; 1–9 or the arrows choose, 0 or the right soft key shows more. Choosing your own takes it back |
| Reply | For a message the server has |
| Edit | Your own text messages |
| Copy text | Where there are words |
| Forward | To a chat in the inbox. It warns before a message leaves encryption; an encrypted file can't go to an unencrypted chat |
| Delete | Your own. Asks first |
| Details | Sender (and iMessage address), time, delivery, edits, encryption, reactions, who has read it |

Nothing but Details is offered for a deleted message, one not yet decrypted, or a call, except what applies to your own
unsent message. A bridged chat offers only what its network says it can do (`com.beeper.room_features`), including its
limit on text length. While a reply or an edit is being written, the left soft key or Back cancels it.

## Names of iMessage contacts

A person on iMessage through Beeper is known by a number or an email address. The name comes from the phone's own
contacts, if KaiOS lets the app read them, and else from the list Samtal for Android uploads, encrypted, when **Contact
names on my other devices** is turned on there (Settings → Chat & messaging; off by default; BRG-10 in
[`../spec`](../spec)). The app needs the account's backup key to read it: the recovery key, or a verification that
passes it on. A number saved without its country code matches nothing. A contact's name is never put in what is sent.

Neither source has been tried on a phone.

On a photo, OK shows it full screen. On a voice message or recording, OK plays and pauses it; it stops when the chat is
left. A file over 12 MB, or a picture over 24 megapixels with no smaller copy, isn't opened. Video and other files only
say what they are. Apart from text, only reactions and forwarded messages are sent.

## Known limits

- One account. No browser (SSO) sign-in.
- No search, room creation, invites, profile or label editing. No typing notices or pins.
- No new attachments can be sent. No video or file viewing, no link previews, no network pictures or avatars.
- Legacy Matrix (`m.call`) calls can't be answered, and bridged chats can't be called. There is no key to turn the camera
  off during a video call.
- Messages of the most recent chats, decrypted, are kept on the phone so that they can be read at once. They are
  encrypted at rest, which protects little: see [what is kept on the phone](docs/architecture.md#what-is-kept-on-the-phone).
- Before the account has loaded, a saved chat can only be read and written in: no message actions, photos or calls.
- A message still waiting when you sign out is lost; the question says so.
- A browser can't keep the access token encrypted. The token is in the app's storage, and in Cache Storage for push.

## Shared requirements

`npm run spec` runs the vectors of [`../spec`](../spec) against `src/rules/`.

| Requirement | Here |
| --- | --- |
| SRV-1, BPR-1, SYN-1 | Done |
| BPR-2 (Beeper's emailed code) | Done |
| SRV-2 | Password only; no browser (SSO) sign-in |
| SRV-3 | The session survives a restart. A browser can't keep the token encrypted |
| E2E-1, E2E-3 | Done: recovery key or passphrase, or comparing emojis with another device |
| E2E-2 | Done |
| BRG-1, BRG-2, BRG-3 | Network name, contact name and bot left out. No network pictures |
| BRG-6, BRG-7 | Done, but no link previews; view-once and unfetched media only say what they are |
| BRG-9 | Photos, stickers and voice messages that Beeper's bridges encrypt open. Checked against the Android tests' samples |
| BPR-5 | Low priority chats and, on Beeper, done ones are listed apart; the app can't archive yet. Left out altogether, as in the Android app: trashed, snoozed, blocked, hidden by a label, spaces and rooms that moved |
| LBL-1 | Hidden labels are left out; labels aren't shown or edited |
| MSG-1 | Replies, reactions, edits, deletions, copying, forwarding and details; read receipts. No typing notices or pins |
| MSG-4 | Only the actions that apply are offered |
| BRG-5 | The actions and reactions a network doesn't support aren't offered, and its text length limit holds |
| BPR-6, BRG-10 | As above for iMessage; the phone's contacts are unchecked |
| MSG-2, MSG-3, BRG-4, BRG-8, BPR-3, BPR-4 | Not yet |
| NTF-1 | A chat muted on its network or by a label stays quiet, and so does one the account's push rules mute |
| NTF-2, NTF-3 | The person or group, and the message while the app runs; "New message" when it is closed. A tap opens the chat. No Reply or Mark as read |
| NTF-4 to NTF-6 | Not yet. Notifications can only be turned off, in Options |
