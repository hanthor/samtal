# The shared specification

What a Samtal client has to do with Matrix, Beeper and bridged conversations, written once for every platform.

- [`requirements.md`](requirements.md): the requirements, numbered, with the Android test of each and what KaiOS can do.
- `vectors/`: inputs and expected answers, for the rules that don't depend on a platform.

## Running the vectors

Android: `./gradlew :app:testDebugUnitTest --tests '*SpecTest'` (part of the normal unit tests).

JavaScript, such as a KaiOS app: write an adapter around the app's own code and run

    node spec/run.mjs path/to/adapter.mjs

It lists what the adapter doesn't answer yet and fails on a wrong answer; `--strict` also fails on anything missing.

```js
import { phoneNumber } from '../src/phone.js';
export default {
  phoneNumber: ({ typed }) => phoneNumber(typed), // undefined counts as null
};
```

The adapter has to call the code the app ships. A copy written for the test proves nothing about the app.

## Functions

Each case is `{name, fn, in, out}`. A field that `out` lists and that has no value is `null`.

| `fn` | `in` → `out` |
|---|---|
| `isBeeper` | `server` as typed → whether it is Beeper (`beeper.com` or below it); such an account also needs classic `/sync` |
| `serverNameFromMxid` | `value` → the server name of a Matrix ID, `@` optional, else `null` |
| `namesServer` | `value` → whether a server can be asked how it signs people in |
| `typedMxid` | `value` → the Matrix ID with its `@`, else `null` |
| `effectiveServerInput` | `homeserver`, `user` fields → the server to use |
| `phoneNumber` | `typed` → international number, else `null` |
| `phoneBridges` | bridge `names` → `[{name, label}]` that take a number, sorted by label |
| `likeliestBridge` | bridge `names`, `botId` → the name to ask first |
| `parseBridge` | `m.bridge` state `content`, event `sender` → `{id, name, botId, roomType, channel, title, fromBot, login, avatarUrl}` or `null` |
| `saysDirect` | `botId`, `fromBot`, `userId`, `beeper` account → whether the bridge's word makes this a chat of two |
| `messageActions` | room feature `features` content or `null`, facts about a `message` → which of `reply`, `copy`, `edit`, `delete`, `forward`, `react` are offered |
| `contactAddress` | `userId` → the phone number or email address an iMessage user's ID is made of, else `null` |
| `contactNamesKey` | `backupKey` (unpadded base64) → the key of the contact names event |
| `openContactNames` | `backupKey`, `userId`, the event's `content` → names by address, or `null` |
| `bridgeIdentifiers` | member `profile` → the person's number, email or username there |
| `parseBridgeStatus` | `bridge` name, `whoami` `body` text → `{label, logins: [{name, state}]}` or `null` |
| `parseSendStatuses` | room `events`, `botId` → event ID to `Delivered`, `Unconfirmed` or `Failed` |
| `roomFeature` | `com.beeper.room_features` `content`, `query` and its arguments (`ageMillis`, `edited`, `key`, `kind`, `mimeType`, `size`) → the answer. `checkFile` answers `ok`, `unsupported` or `tooLarge`; `present` says whether the content means anything |
| `fromBridge` | `sender`, `botId` → whether the sender is that bridge |
| `messageExtras` | `event`, `fromBridge` → `{profile, videoCall, viewLimit, unfetchedType, previewUrls}` as far as it may be believed |
| `bridgeNotes` | `events`, `botId` → `{transcripts, viewsLeft}` by event ID |
| `allowNotification` | a Beeper account's sync `response`, `roomId`, `mention` (`null` when unknown), `now` → whether labels and network mutes let it notify |
| `conversationState` | `response`, `roomId`, `lastTimestampMillis`, `beeper`, `pinned` (the favourite tag) → `{archived, pinned, labels, hidden}`. `labels` are the tags, sorted. No `m.lowpriority` tag is set in these cases |
| `notificationRules` | `content` (`Full`, `Name`, `Hidden`), `appLock`, `lockedRooms`, `roomId` → `{content, actions, shortcut}` |
| `beeperSendCode` | `email`, the service's `answers` in order → `{result, requests: [{path, body}]}`; `result` is the request ID, `noAccount` or `failed` |
| `beeperAnswer` | `request`, `code`, the service's `status` and `body` → `{result, requests}`; `result` is `{token}`, `{triesLeft}`, `spent` or `failed` |
| `startChat` | `bridge`, `userId`, `number`, the server's `status` and `body` → `{request: {method, path}, result}`; `result` is `{roomId, name}`, `notFound`, `unsupported` or `failed` |

## Changing a requirement

Change the vector or the requirement first, then each client. `SpecTest` fails when `requirements.md` names a test or
vector file that isn't there.
