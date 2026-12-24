# Samtal in the browser (a trial)

The phone app's own screens, drawn by Compose Multiplatform, on the Matrix Rust SDK compiled to WebAssembly.

| Folder | What it is |
| --- | --- |
| `core/` | The Matrix Rust SDK and a thin layer over it that the app calls. Messages and keys stay in the browser's IndexedDB. Its `build.sh` also builds the call engine and fetches LiveKit's client. |
| `app/` | The web app: sign-in, the list of chats and a conversation. |
| [`../shared/`](../shared/README.md) | The screens and looks both apps compile. |

The texts come from the phone app's `strings.xml` files, in every language it has.

## Build and run

```sh
web/core/build.sh                                 # needs Rust and wasm-bindgen; about ten minutes the first time
./gradlew -p web :app:wasmJsBrowserDistribution
python3 -m http.server 8090 --directory web/app/build/dist/wasmJs/productionExecutable
```

Then open <http://localhost:8090>. Away from `localhost` the site has to be served over HTTPS: browsers only offer
what the encryption and the one-tab-at-a-time lock need to pages that are.

## What it does

- Signs in with a password or through the server's own page (SSO), and stays signed in.
- Lists chats, and shows and sends messages, encrypted ones included; takes the recovery key.
- Replies, reactions, editing, deleting and copying, from the phone's menu: right-click a message, or hold it down.
- Photos, videos, recordings and files: picked, dropped on the page or pasted. Photos are made smaller and lose what the
  camera stored in them, such as the place, as on the phone.
- Voice and video calls, encrypted, of the kind the phone app and Element Call make (so far only tried between two browsers): ringing, declining, group
  calls, screen sharing, reactions, raised hands, and what became of each call in the conversation.
- Dark theme, wide and phone-sized windows, the phone app's languages.

## What it doesn't do yet

- Recording voice messages, any emoji as a reaction (only the seven quick ones), forwarding, search, notifications, starting a chat, settings, more than
  one account.
- Ringing needs the page open; a page opened or reloaded while it rings shows the running call instead. Leaving a message
  after an unanswered call is the phone's alone, and so is choosing where a call plays.
- Password managers find nothing to fill in: Compose draws its text fields itself, with no form field on the page.
- Two tabs at once: a second one only says that Samtal is already open.
- Fonts of its own for Chinese and emoji: Compose fetches those from Google's font server (`fonts.gstatic.com`) when a
  text needs them, so Google sees the visitor's address and roughly which characters. They should come with the site.
- Nothing here is built or tested by CI, and it isn't published anywhere.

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
