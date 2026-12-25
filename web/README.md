# Samtal in the browser (a trial)

The phone app's own screens, drawn by Compose Multiplatform, on the Matrix Rust SDK compiled to WebAssembly.

| Folder | What it is |
| --- | --- |
| `core/` | The Matrix Rust SDK and a thin layer over it that the app calls. Messages and keys stay in the browser's IndexedDB. Its `build.sh` also builds the call engine and fetches LiveKit's client. The SDK is the published one with a small patch, which `sdk.sh` explains; run that before using `cargo` there by hand. |
| `app/` | The web app: sign-in, the list of chats and a conversation. |
| [`../shared/`](../shared/README.md) | The screens and looks both apps compile. |

The texts come from the phone app's `strings.xml` files, in every language it has. The fonts for emoji and for scripts that
the app's own font lacks come with the site (`noto/`): the build fetches them, so that visitors' browsers don't ask Google.

## Build and run

```sh
web/core/build.sh                                 # needs Rust and wasm-bindgen; about ten minutes the first time
./gradlew -p web :app:wasmJsBrowserDistribution
python3 -m http.server 8090 --directory web/app/build/dist/wasmJs/productionExecutable
```

Then open <http://localhost:8090>. Away from `localhost` the site has to be served over HTTPS: browsers only offer
what the encryption and the one-tab-at-a-time lock need to pages that are.

## Published

Each change on main goes to <https://hanthor.github.io/samtal/>, by the same workflow. `core/notices.py` writes the
licenses of everything in it to `notices.txt` there.

A browser keeps the account's keys and messages for the whole host, not for one folder: every other page on
`hanthor.github.io` could read them. So nothing that isn't trusted as much as Samtal belongs there.

## What it does

- Signs in with a password or through the server's own page (SSO), and stays signed in.
- Lists chats, and shows and sends messages, encrypted ones included; takes the recovery key.
- Starts chats with people one knows, whom the server's directory has or by Matrix ID, and opens the one there is
  already; starts groups. Invitations wait above the list to be accepted, declined or blocked.
- Finds chats by name, and messages by their words: those this browser has, encrypted ones included, and through the
  server older ones that aren't encrypted. A click goes to the message. Right-click a chat, or hold it down, to pin, mute, archive or leave it or mark it unread.
- Replies, reactions with any emoji, forwarding, editing, deleting and copying, from the phone's menu: right-click a message, or hold it down.
- Photos, videos, recordings and files: picked, dropped on the page or pasted. Photos are made smaller and lose what the
  camera stored in them, such as the place, as on the phone.
- Polls: asking, voting, changing a vote, who voted for what, and ending them.
- Voice messages, recorded and played. Browsers record Ogg, MP4 or WebM; the first of these that this one can is sent.
- Notifications of messages, invitations and calls while the page is open but not in front, by the account's own rules,
  and the number of unread chats in the tab's title.
- Voice and video calls, encrypted, of the kind the phone app and Element Call make (so far only tried between two browsers): ringing, declining, group
  calls, screen sharing, reactions, raised hands, and what became of each call in the conversation.
- Beeper accounts: their server's sliding sync leaves out bridged chats, so they use the older sync (`core/src/classic.rs`). Tried
  against Synapse only, not with a Beeper account.
- Accounts with hundreds of chats: tried with 700, over both kinds of sync. The newest show their messages first; the
  rest fill in over the first minute or two after signing in.
- Shows who is typing, and tells others so.
- Settings: name and picture, light or dark theme, whether others see what was read or that one types, the account's
  devices and signing them out, and unblocking people.
- Dark theme, wide and phone-sized windows, the phone app's languages.

## What it doesn't do yet

- Finding encrypted messages from before this browser signed in that haven't been scrolled to yet; the phone fetches them
  while it searches.
- More than one account, linking a device with a QR code, and the phone's other settings.
  Muting is on or off, not for a while.
- Threads, pinned messages, link previews, and a chat's details, such as who is in it.
- Notifications need the page open: there is no push. Chrome on Android shows none for a site that isn't installed.
- Ringing needs the page open; a page opened or reloaded while it rings shows the running call instead. Leaving a message
  after an unanswered call is the phone's alone, and so is choosing where a call plays.
- Password managers find nothing to fill in: Compose draws its text fields itself, with no form field on the page.
- Two tabs at once: a second one only says that Samtal is already open.
- CI builds it and sees that it opens (`.github/workflows/web.yml`), no more.

## Calls

They run on the engine the phone app uses through Element's library, [matrix-rust-rtc](https://github.com/element-hq/matrix-rust-rtc)
(AGPL-3.0), here built for browsers at a pinned commit, with [LiveKit's client](https://github.com/livekit/client-sdk-js)
carrying sound and pictures.

- `core/src/calls.rs` sends and receives what the engine asks for.
- `app/src/wasmJsMain/resources/calls.js` runs one call: engine, microphone, camera, screen.
- `app/src/wasmJsMain/kotlin/Calls.kt` turns that into the phone's call screen. Pictures are `<video>` elements *behind*
  the page's canvas, seen through holes it leaves for them, so names and buttons can lie on top.

A browser that hasn't been given the recovery key can't be trusted with a call's keys, so it asks for that first. The
home server needs a LiveKit service, as for the phone app; `dev/matrix/` sets one up.

## Typing

Compose reads keys from a hidden field and writes its text back into it a frame or two later, so letters typed quickly
came out in the wrong order, and deleting everything at once could leave the field dead. `resources/typing.js` corrects
what Compose is told, and holds Enter back until what was typed before it is there (seen with Compose Multiplatform 1.13.0; try without it after an update).
