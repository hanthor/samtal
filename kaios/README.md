# Samtal for KaiOS 4 (a prototype)

A small Matrix and Beeper client for a flip phone with a 240×320 screen and no touch, such as the TCL Flip 4 5G. It is a
web app on [matrix-js-sdk](https://github.com/matrix-org/matrix-js-sdk), with the SDK's Rust encryption as WebAssembly.

**It has not run on a KaiOS phone, or signed in to Beeper.** It has been driven in Chromium and in Firefox 123 (the engine line of KaiOS 4) at 240×320 against a
local Synapse: password sign-in, recovery key, encrypted messages both ways, a restart, a made-up bridged room, and voice calls between two copies of it with a made-up microphone.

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
| Up, Down | Move between chats, messages and fields |
| OK | Open, send, or the action named above it |
| Soft keys | The actions named above them |
| Back | One level up; stops the ringing of a call |
| Call, End | Call the person in the chat, answer; decline, hang up |

## Voice calls

In an encrypted chat of two that isn't bridged: Options, Voice call, or the green key. The sound goes from phone to phone,
encrypted, and no call server takes part (Matrix's `m.call.*` events, in the SDK). That sets its limits:

- It reaches this app and others that make this older kind of call. Samtal for Android and the web call through a server
  (MatrixRTC) instead, and the two kinds can't reach each other.
- Two phones on mobile data often can't connect directly. That takes a relay (TURN), which the home server has to offer.
  Without one, `turn.matrix.org` is asked for the phone's outside address (STUN), and so learns that address. The other
  person's phone learns it too.
- It rings only while the app is open. Whether it does with the flip closed, and where the sound comes out, is unknown.

An invite or answer that isn't encrypted is refused, since the server could have made it up. `src/callscreen.ts` knows
nothing of Matrix, so that other kinds of call can use it.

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
| BPR-5 | Archived chats are listed apart; the app can't archive yet |
| LBL-1 | Hidden labels are left out; labels aren't shown or edited |
| MSG-1 | Read receipts only |
| MSG-2, MSG-3, BRG-4, BRG-5, BRG-8, BRG-9, BPR-3, BPR-4, BPR-6 | Not yet. No media is shown at all |
| NTF-1 to NTF-6 | No notifications |

## Installing it as an app

`public/manifest.webmanifest` is there for that, untried. A store-bought phone is reported to refuse the root access
KaiOS's sideloading tool needs
([notes](https://github.com/joseph-ehler/flip-map/blob/main/research/kaios4-platform.md)), which leaves the KaiStore's test-device
route. Whether a packaged app may run WebAssembly there is unknown.
