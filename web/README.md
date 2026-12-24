# Samtal in the browser (a trial)

The phone app's own screens, drawn by Compose Multiplatform, on the Matrix Rust SDK compiled to WebAssembly.

| Folder | What it is |
| --- | --- |
| `core/` | The Matrix Rust SDK and a thin layer over it that the app calls. Messages and keys stay in the browser's IndexedDB. |
| `app/` | The web app: sign-in, the list of chats and a conversation. |
| [`../shared/`](../shared/README.md) | The screens and looks both apps compile. |

The texts come from the phone app's `strings.xml` files, in every language it has.

## Build and run

```sh
web/core/build.sh                                 # needs Rust and wasm-bindgen; about five minutes the first time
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
- Dark theme, wide and phone-sized windows, the phone app's languages.

## What it doesn't do yet

- Calls, recording voice messages, any emoji as a reaction (only the seven quick ones), forwarding, search, notifications, starting a chat, settings, more than
  one account.
- Password managers find nothing to fill in: Compose draws its text fields itself, with no form field on the page.
- Two tabs at once: a second one only says that Samtal is already open.
- Fonts of its own for Chinese and emoji: Compose fetches those from Google's font server (`fonts.gstatic.com`) when a
  text needs them, so Google sees the visitor's address and roughly which characters. They should come with the site.
- Nothing here is built or tested by CI, and it isn't published anywhere.
