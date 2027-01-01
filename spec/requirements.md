# Requirements

These describe what Samtal for Android does today. A test name in backticks is the Android test that holds it; the
`ZZ…` ones run on an emulator against Synapse. **No requirement marked (Beeper) has been tried against a real Beeper
account or bridge**: their tests use made-up answers, so passing them says nothing about what Beeper sends now.

KaiOS column: **yes** can be met by a web app; **partly** needs a change or depends on something unchecked; **no**
needs something KaiOS 4 or a browser page doesn't give. These are judgements from the platform, not tests on a phone.

## Servers and sign-in

| ID | Requirement | Vectors | Android tests | KaiOS |
|---|---|---|---|---|
| SRV-1 | The server field takes a server name, a URL or a Matrix ID; a blank field takes the server from the user name. | [servers](vectors/servers.json) | `HomeserverDiscoveryTest` | yes |
| SRV-2 | Only the ways of signing in that the server has are offered (password, browser, QR code). | | `OnboardingTest.onlyWhatTheServerHasIsOffered`, `ZZZZBrowserSignInIntegrationTest` | partly: no QR code without camera work |
| SRV-3 | A restart keeps the session and the device; signing out leaves nothing to restore. Keys and tokens are not stored in the clear. | | `ZZZSessionRestoreIntegrationTest` | partly: a browser has no Keystore |
| BPR-1 (Beeper) | `beeper.com` and its subdomains are Beeper. | [servers](vectors/servers.json) | `BeeperTest.beeperIsKnownByItsServers` | yes |
| BPR-2 (Beeper) | An existing account signs in with an emailed code; no account is ever created. A wrong code can be typed again while Beeper allows it, and Beeper's own failure doesn't use the code up. The page says Samtal isn't Beeper's. | [beeper-api](vectors/beeper-api.json) | `BeeperTest`, `OnboardingTest.beeperSignsInWithACodeFromTheEmail` | partly: unchecked whether `api.beeper.com` answers a web page (CORS) |

## Sync, encryption and messages

| ID | Requirement | Vectors | Android tests | KaiOS |
|---|---|---|---|---|
| SYN-1 (Beeper) | A Beeper account also runs classic `/sync`, because sliding sync leaves bridged rooms out. Other servers don't. | [servers](vectors/servers.json) (`isBeeper`) | `ClassicSyncTest`, `ZZClassicSyncIntegrationTest` | yes |
| E2E-1 | Messages in encrypted rooms are sent encrypted and decrypted, and another client can read them. | | `ZZConversationActionsIntegrationTest` | yes, if the crypto WebAssembly runs on the phone (unchecked) |
| E2E-2 | Rooms that aren't encrypted are marked in the list and above the message box; no call or live location starts from them. | | `UnencryptedRoomsTest` | yes |
| E2E-3 | Recovery key, device verification and key backup bring back history on a new device. | | `ZZAccountSecurityIntegrationTest`, `RecoveryTest` | yes |
| MSG-1 | Reply, edit, delete, forward, reactions, typing and read receipts reach the other client. | | `ZZConversationActionsIntegrationTest` | yes |
| MSG-2 | Threads, pinned messages and polls work both ways. | | `ZZPinsAndThreadsIntegrationTest`, `ZZPollsIntegrationTest` | yes |
| MSG-3 | An invitation can be accepted, declined or blocked, and strangers' pictures aren't loaded before. | | `MessageRequestsTest`, `ZZMessageRequestsIntegrationTest` | yes |
| MSG-4 | A message offers reply, copy, edit, delete, forward and react only where they apply: nothing for one that is deleted, undecrypted or a call, edit and delete for one's own only, and what the room's network can't do (BRG-5) not at all, except that what never reached the server can always be taken back. A quoted message shows with its reply, reactions show with their counts, and one's own can be taken back. Deleting asks first. | [message-actions](vectors/message-actions.json), [room-features](vectors/room-features.json) | `RoomFeaturesTest`, `ZZConversationActionsIntegrationTest` | yes |

## Bridged conversations

| ID | Requirement | Vectors | Android tests | KaiOS |
|---|---|---|---|---|
| BRG-1 | A room's network comes from `m.bridge` or `uk.half-shot.bridge` state and shows on the conversation. | [bridges](vectors/bridges.json) | `BridgesTest`, `ZZListFiltersIntegrationTest` | yes |
| BRG-2 | A chat with one person on a bridge goes by their name, and the bridge's bot is left out of names and people. | | `BridgesTest.theBotIsNotPartOfTheName`, `ZZReadingAndBridgesIntegrationTest` | yes |
| BRG-3 | A room is a chat of two on a bridge's word only when the account's own Beeper bot says so about its own contact. | [bridges](vectors/bridges.json) (`saysDirect`) | `BridgesTest.onlyTheAccountsOwnBridgeMakesARoomSomeonesDirectChat` | yes |
| BRG-4 | A person's number, email or username on the network comes from their profile; the Beeper Matrix ID is never shown as one. | [bridges](vectors/bridges.json) | `BridgesTest.bridgeIdentifiersComeFromProfileMetadata` | yes |
| BRG-5 | What the network can't do (reply, edit, delete, reactions, polls, file types and sizes) isn't offered. | [room-features](vectors/room-features.json) | `RoomFeaturesTest` | yes |
| BRG-6 (Beeper) | An own message says "Not delivered" or "Delivered" as the room's bridge bot reports; nobody else is believed. | [send-status](vectors/send-status.json) | `SendStatusTest` | yes |
| BRG-7 | A relayed message shows the writer's own name and picture, and calls, view-once media, unfetched media and sent link previews show as such. Apart from previews, only the bridge is believed. | [bridged-messages](vectors/bridged-messages.json) | `BridgedMessagesTest` | yes |
| BRG-8 (Beeper) | View-once media opens only after the bridge counted the view, can't be saved, shared or captured, and is deleted after. | | `BridgedMessagesTest.mediaForOneLookOpensWhenTheBridgeAgrees` | partly: a web app can't stop screenshots |
| BRG-9 (Beeper) | Photos and files a bridge sends in Beeper's own encryption open. | | `BeeperFilesTest`, `ZZBeeperFilesIntegrationTest` | yes |

## Beeper's extras

| ID | Requirement | Vectors | Android tests | KaiOS |
|---|---|---|---|---|
| BPR-3 (Beeper) | New chat takes an international phone number and offers the account's WhatsApp, Signal and Telegram bridges; no country is guessed. | [phone-numbers](vectors/phone-numbers.json), [beeper-api](vectors/beeper-api.json) | `BeeperPhoneChatTest` | partly: CORS as BPR-2 |
| BPR-4 (Beeper) | Each bridge's connection state is listed, read-only. One that doesn't answer doesn't hide the others. | [bridges](vectors/bridges.json) (`parseBridgeStatus`) | `BeeperBridgeStatusTest`, `BridgesPageTest` | partly: CORS |
| BPR-5 (Beeper) | A chat done in Beeper is archived until a newer message; archiving sets Beeper's marker where the server has it, else the `m.lowpriority` tag. | [marks](vectors/marks.json) | `BeeperArchiveTest` | yes |
| BPR-6 (Beeper) | Contacts from the phone's address book name iMessage people: those whose Beeper Matrix ID is made of a phone number or email address. A contact's name is never put in what is sent; only BRG-10 uploads names. | [contact-names](vectors/contact-names.json) (`contactAddress`) | `BridgedContactsTest` | partly: a privileged KaiOS app can ask for the contacts (unchecked on a phone), a web page can't |
| BRG-10 (Beeper) | A device with the contacts can share names with the account's other devices, off until the user turns it on after being told what is uploaded. Only addresses of people in its iMessage chats, with their contact names, go into the account data event `dev.send.contact_names`, encrypted (below); turning it off writes `{}`. A device with the phone's own contacts uses those first. | [contact-names](vectors/contact-names.json) | `ContactNamesTest` | yes, once the device is verified and has the backup key |

### The contact names event (BRG-10)

`dev.send.contact_names`, global account data: `{"v": 1, "iv": …, "ciphertext": …}`, or `{}` for nothing shared.

- Key: HKDF-SHA256 of the key backup's 32-byte private key (the secret `m.megolm_backup.v1`), 32 zero bytes of salt,
  info `dev.send.contact_names.v1`, 32 bytes. Every verified device has that private key or can be given it, and the
  server never does.
- AES-256-GCM with a fresh 12-byte IV; additional data `dev.send.contact_names|1|<the account's user ID>`; the 16-byte
  tag follows the ciphertext. `iv` and `ciphertext` are unpadded base64.
- Plain text: UTF-8 JSON `{"names": {"<address>": "<name>"}}`, filled with spaces to a multiple of 4096 bytes. An
  address is what `contactAddress` answers. At most 5000, each name at most 100 UTF-16 units: under 1 MB at worst,
  usually a few KB. It is written whole, and only when the names differ from what was last written.
- A reader that can't open it shows what it would have shown without it.

The server still learns that the event exists, when it changes and its size to 4 KB. With two devices sharing, the
last write wins. A new key backup needs sharing to be turned on again.

## Labels, mutes and notifications

| ID | Requirement | Vectors | Android tests | KaiOS |
|---|---|---|---|---|
| LBL-1 | Labels are `u.` room tags; other apps' tags are left alone. A label can hide its conversations or limit them to mentions or nothing. | [marks](vectors/marks.json) | `RoomMarksTest`, `ZZListFiltersIntegrationTest` | yes |
| NTF-1 (Beeper) | A chat muted on its network (`com.beeper.mute`) stays quiet. | [marks](vectors/marks.json) | `RoomMarksTest.aChatMutedOnItsNetworkStaysQuiet` | yes |
| NTF-2 | A new message notifies with Reply and Mark as read, also when the app is closed; muted rooms stay quiet; what was read elsewhere loses its notification. | | `ZZNotificationsIntegrationTest`, `ReadNotificationsTest` | partly: a page in the browser notifies nothing once closed |
| NTF-3 | A bridged chat notifies under the name of the person in it. | | `ZZReadingAndBridgesIntegrationTest.aBridgedChatNotifiesUnderTheNameOfThePersonInIt` | partly: as NTF-2 |
| NTF-4 | Settings choose name and message, name only, or neither; a locked conversation is never named, and the app lock removes the actions. | [notifications](vectors/notifications.json) | `AppLockTest`, `LockedEverywhereTest` | partly: as NTF-2 |
| NTF-5 | Quiet hours silence notifications except from those let through. | | `QuietHoursTest`, `ZZQuietHoursIntegrationTest` | partly: as NTF-2 |
| NTF-6 | Message notifications show the sender's picture and don't name the account. Asked for on 2026-12-30 and still in [PR 320](https://github.com/hanthor/samtal/pull/320); add its tests here when it merges. | | | partly: as NTF-2 |

## Not covered here

Calls, the widget, Android Auto, sharing into the app, scheduled send, translation, read-aloud and the other features
in [`docs/FEATURES.md`](../docs/FEATURES.md) aren't Matrix or Beeper protocol rules and have no entry yet.
