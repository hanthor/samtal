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
