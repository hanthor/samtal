# Calls

Voice and video calls over MatrixRTC and LiveKit, end-to-end encrypted in encrypted chats, in the formats that Samtal
for Android and Element Call use: membership in `org.matrix.msc3401.call.member` state, media keys in encrypted to-device
messages, and tokens from the call service's `/sfu/get`.

**Calls have not been tried on a phone.** They are tested in Firefox 123 on a computer ([testing.md](testing.md)).

## Using them

- In a chat, the right soft key is **Call** (voice or video); the green key places a voice call. A chat on a bridge can't
  be called: its people never hear a Matrix call.
- A voice call is heard in the earpiece, a video call on the loudspeaker; the left soft key switches.
- Starting a call in a two-person chat rings the other person, and gives up after 60 s. In a larger group, members are
  told there is a call but aren't rung.
- A running app, in front or behind, rings with an Answer screen. A closed one can only be rung by a push
  ([push.md](push.md)).
- Calls need a verified device, or the others may not hear you.
- A chat that is encrypted is never called in the clear: without `RTCRtpScriptTransform` the app refuses.
- The homeserver needs a call service: the one it names (MSC4143 endpoint or well-known file), or else one another member
  of the call is using.

## How it is put together

| File | Does |
| --- | --- |
| `src/call-rules.ts` | Which events ring, which chats can be called |
| `src/call-ui.ts` | Ringing and in-call screens |
| `src/call.ts` | Membership and keys (matrix-js-sdk), media (livekit-client). Loaded when a call starts |
| `src/call-audio.ts`, `public/call-worklet.js` | Earpiece, loudspeaker, tones, wake lock |

On KaiOS the earpiece is an audio channel: only an `AudioContext` made for `telephony` plays through it. A WebRTC track
can't be connected to that context directly, so two worklets carry the samples from one audio graph to the other. If that
fails, the call is played on the loudspeaker.

Video is sent small (320×240, 15 frames a second, VP8, no simulcast).

## The call test

Whether KaiOS lets the app use the microphone and camera, rewrite frames (which encryption needs) and play in the earpiece
is what the call test answers: **Options → Test calls on this phone**. It also builds as an app of its own:

```sh
npm run build && ./calltest-zip.sh     # calltest.zip
```

It sends nothing anywhere. Press OK, answer where each tone was heard with 1, 2, 3 or 0, and photograph the summary.

## The microphone

Calls ask for echo cancellation and noise suppression, and for **no** automatic gain control, which turns up the room and
the echo along with a voice close to the phone. Whether KaiOS's microphone path honours it is **untested**.
