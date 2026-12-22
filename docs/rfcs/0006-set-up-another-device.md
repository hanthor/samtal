# RFC 0006: Set up another device from this one

**Status:** Built: Settings → Devices → Link a device shows a code; scanning the new device's code isn't · **Size:** M · **Needs:** a homeserver with QR sign-in

## The problem
Send can sign in by scanning a QR code from another app, but it can't be that
other app. Whoever has Send as their only app needs a password and the recovery
key to set up a tablet or a computer, and the recovery key is what people lose.

## What Send would do
- Settings → Devices → **Add a device**: show a QR code, or scan the one the new
  device shows.
- Both sides show that the connection is safe, you confirm on this phone, and
  the new device is signed in, verified and able to read old messages.
- Between two phones it reads like Android's own "Set up another device".

## How
The SDK that Send pins has this side of it:
`Client.newGrantLoginWithQrCodeHandler()`, its progress steps from
`EstablishingSecureChannel` to `SyncingSecrets`, named errors, and
`checkQrGrantLoginSupport()` to know beforehand whether it works (checked in its
classes, not tried). The scanner is there from signing in.

## Privacy and safety
This hands over the account with all its keys, so it is the most dangerous
button in the app:
- the phone's screen lock is asked for first;
- a warning says never to do this because someone on the phone or in a chat asked
  for it;
- the device list shows the new device at once, with a way to sign it out.

## Testing
- Unit: each step and each error has its screen.
- CI: only with a homeserver that signs in through OAuth, which the test setup
  (plain Synapse) isn't. It would need Matrix Authentication Service as well.
- Two real devices.

## Not included
Moving Send's own settings to the other device.

## Alternatives
Explain the recovery key better. Worth doing anyway, but it doesn't help those
who have lost it.

## Open questions
- Is it worth adding Matrix Authentication Service to CI? QR sign-in, which Send
  has already, would be tested by it, too.
