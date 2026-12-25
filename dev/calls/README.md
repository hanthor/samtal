# How fast are calls?

Two ways to find out. Both time the same two things: from the tap on Call until the other phone rings, and from the tap on
Answer until the two hear each other.

| | `speed.sh` | `phones.py` |
| --- | --- | --- |
| Runs on | an emulator, in the "Call speed" workflow | two phones plugged into a computer |
| Apps | Samtal, one build against another | Samtal, Element X, Element Web, Signal, WhatsApp, any other |
| Tells | every step inside Samtal | what a person waits for, from outside the app |
| Good for | which step to make faster, and whether a change did | how Samtal compares, on real networks, servers and pushes |

## The rig

```
             headphones: one cup on each phone's microphone
        ┌──────────────────────────┬──────────────────────────┐
   ┌────┴────┐        microphone   │                     ┌────┴────┐
   │ phone A │        between them ▼                     │ phone B │
   └────┬────┘                 ┌──────────┐              └────┬────┘
        └────────── USB ───────┤ computer ├────── USB ────────┘
                               └────┬─────┘
          its Wi-Fi hotspot, made slower with hotspot.sh, or each phone's own network
```

You need:

- a Linux computer with `adb` (Android platform tools), Python 3 and two USB cables that carry data
- for `--sound`: `arecord` and `aplay` (alsa-utils), wired headphones and a microphone
- for `hotspot.sh`: internet by cable, a Wi-Fi card that can open a hotspot, `tc` and root

On both phones, once:

1. Turn on Developer options and USB debugging, plug the phone in and allow the computer.
2. Sign in to each app with an account of yours, and open a conversation between the two in each.
3. Let every app show notifications, use the microphone, and ring over other apps.
4. Turn off the lock screen while measuring, and turn the call volume all the way up.

Then `dev/calls/phones.py check` says whether both can be measured.

## A series of calls

```
dev/calls/phones.py time --app Samtal   --server matrix.org  --network home --state closed --sound
dev/calls/phones.py time --app Signal                        --network home --state closed --sound
dev/calls/phones.py sum calls.jsonl
```

You make the first call by hand: tap Call on one phone, Answer on the other, hang up. The script remembers where you
tapped and makes the other nine itself.

| Time | Taken from |
| --- | --- |
| Tap on Call, Answer | the touch screen (first call), or the repeated tap |
| The other phone shows the call | Android's log of posted notifications |
| The other phone rings | Android's audio log: a player with the ringtone usage started |
| Both microphones are on | Android's audio log |
| The other is heard | the headphones say a code into one phone; the microphone hears it out of the other (`sound.py`) |
| From mouth to ear | how much later the code arrives, once the call runs |

The phones' clocks are compared with the computer's at every call, to about a millisecond. A tap is known to some 20 ms,
the first sound to about 50 ms. The first sound is the one to compare apps by: each app switches its microphone on when it
sees fit, but one either hears the other or not. The two take turns speaking, so ten calls hear each direction five times.

## What Samtal can't make faster

After Answer, most of the wait is the connection to the media server, which Element Call's core and the server make
between them. One second of it is the server's choice: LiveKit waits that long before it takes the way to a phone behind a
router. If you run your own and it has a public address, tell it not to, in `livekit.yaml`:

```yaml
rtc:
  use_ice_lite: true
```

On the emulator that brought the time from Answer to hearing the caller from 2.8 to 1.9 seconds with the server 40 ms
away, and from 3.7 to 2.8 seconds with 120 ms.

## Like for like

Change one thing at a time, and let the apps take turns: a series of ten, then the next app, then the first again.

- **State of the called phone** (`--state`): `background`, `closed` (its process is gone, a push has to wake it) and
  `asleep` (closed, screen off, and dozing as if it lay on a table; a phone that charges doesn't doze by itself).
- **Network** (`--network` is only a label for the results):

  | | Round trip added | |
  | --- | --- | --- |
  | `hotspot.sh <interface> home` | 10 ms | |
  | `hotspot.sh <interface> mobile` | 60 ms | 10 Mbit/s |
  | `hotspot.sh <interface> far` | 200 ms | a server on another continent |
  | `hotspot.sh <interface> weak` | 250 ms, uneven | 3% lost, 400 kbit/s |
  | the phones' own mobile data | as it comes | `adb shell svc wifi disable`; the only one where the operator's network is tested |

- **Server** (`--server`): Samtal, Element X and Element Web signed in to the same two accounts, then to two accounts on
  another server. The media server (`rtc_foci`) belongs to the homeserver, so it changes with it.
- **App**: Signal and WhatsApp are the ones to reach. They need accounts with phone numbers, so they are measured only on
  phones that have them. Both can connect directly from phone to phone; on one hotspot that is a shorter way than any
  server's. For a fair comparison put one phone on the hotspot and the other on mobile data.

Runs with Samtal also keep its own steps (`SendCallTiming`), which say where a slow call lost its time.

### The wait for the other side's media key

Nothing is heard until the other phone's key is here. Three steps split that wait:

| Step | On | |
| --- | --- | --- |
| `sendToDeviceMessage(<type>) asked`, `answered` | the phone that sends its key | the homeserver has taken it when answered |
| `media key received` | the other phone | the key came with sync, decrypted |
| `others' media decrypted` | the other phone | it is used |

`<type>` is the key's event type. Each step is logged the first time only, and both phones send a key, so read each
direction from one sender and the other receiver:

- **send**: `asked` to `answered`, on the sender;
- **delivery** (federation and sync): `answered` on the sender to `media key received` on the receiver;
- **handling**: `media key received` to `others' media decrypted`, on the receiver. It also holds any wait for the other's
  media itself to arrive.

The `+` numbers count from each phone's own tap, so compare the two phones by the time of day: `adb logcat -v epoch -s
SendCallTiming` (the `steps` in `calls.jsonl` have it). Take from each time how far that phone's clock is off, which
`dev/calls/phones.py check` says; run it right after the calls. A delivery time near zero, or below, means the key was
there before the sender had its answer.

#### What the emulator showed

24 December 2026, from the logs of call-speed run 51675756519: one build, one local homeserver, round trips of 40 and
120 ms added for the emulator and the browser alike, and Element Call in a browser on the other side. Medians and ranges
in milliseconds; the first call since Send was started (2 per cell) apart from later ones (6).

When Alice answers, the caller is in the call already and sends the key once they learn that she joined:

| | 40 ms, first | 40 ms, later | 120 ms, first | 120 ms, later |
| --- | --- | --- | --- | --- |
| own `sendToDeviceMessage` asked to answered | 56 (51 to 62) | 56 (53 to 65) | 132 (131 to 133) | 129 (128 to 131) |
| `joining` to `media key received` | 744 (730 to 759) | 447 (417 to 563) | 1138 (1129 to 1148) | 731 (701 to 759) |
| membership state event `answered` to key | 256 (248 to 264) | 213 (193 to 264) | 410 (394 to 426) | 376 (339 to 405) |
| `media server connected` to key | 154 (122 to 186) | 129 (105 to 178) | 252 (228 to 277) | 233 (198 to 258) |
| `media key received` to `others' media decrypted` | 72 (43 to 101) | 37 (17 to 90) | 47 (40 to 54) | 69 (38 to 96) |

When Alice calls, the test lets the other side join only after the ring is out, so the time from the tap to the key
(3.4 to 6.5 s) is mostly that joining and says nothing about the key. `connected` is when the other side is there:

| | 40 ms, first | 40 ms, later | 120 ms, first | 120 ms, later |
| --- | --- | --- | --- | --- |
| own `sendToDeviceMessage` asked to answered | 75 (73 to 77) | 64 (57 to 94) | 169 (145 to 193) | 140 (133 to 147) |
| `connected` to `media key received` | 134 (124 to 143) | 150 (122 to 186) | 338 (337 to 340) | 256 (247 to 313) |
| `media key received` to `others' media decrypted` | 230 (32 to 428) | 18 (10 to 386) | 88 (80 to 96) | 122 (99 to 128) |

The key also came after `media server connected` in every call (when calling, 1.9 to 4.0 s after, again mostly the other
side joining). Membership went as state events; no sticky events were sent.

What this says about the four candidates:

- **send**: this app's own send takes, in the median, a round trip and 10 to 50 ms more. The other side's send, the one that makes
  us wait, isn't logged: **open**.
- **federation**: one homeserver, so **not measured**.
- **sync delivery**: can't be told apart from the other side's send and from how fast it reacts to the join. All three
  together took at most 426 ms after our membership was answered, so **none of them cost seconds here**; on phones it's
  **open**.
- **handling**: from the SDK's `Received a to-device event` to `media key received` took 5 to 101 ms, and from there to
  decrypted media at most 101 ms when answering and 428 ms when calling (which includes waiting for the media itself).
  **Not the source of a wait of seconds** on the emulator.

So the emulator doesn't reproduce the 4 s, and nothing in it points at this app. Still unmeasured on two phones: each
side's send, delivery between them (with the clock offsets, as above), federation between two servers, and handling on
real hardware. Check too where the 4 s were counted from: the `+` of the calling phone includes the time until the other
one joins.
