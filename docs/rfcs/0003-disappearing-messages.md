# RFC 0003: Messages that don't stay

**Status:** Proposed · **Size:** L · **Needs:** a homeserver that deletes old messages

## The problem
Signal and WhatsApp can clear a conversation after a day or a week. In Send,
whatever was written stays on every phone and on the homeserver for good.

## What Send would do
- Details → "Disappearing messages": Off, 1 day, 1 week, 4 weeks. Everyone sees
  who changed it, as a line in the conversation.
- Messages older than that go from this phone: text, media, search index, stars
  and notifications.
- The page says plainly what this can't promise: other apps may keep messages,
  and anyone can take a screenshot.
- It isn't offered where the homeserver doesn't delete as well, because then the
  promise would be empty.

## How
The SDK that Send pins has the parts for retention by conversation: the state
event type `RoomRetention`, `RoomRetentionPolicy`, the homeserver's
`fetchRetentionConfiguration()` with its limits, and
`subscribeToEffectiveRetention()` (checked in its classes, not tried).

## Privacy and safety
This is a safety feature, so a half-working one is worse than none. The wording
matters as much as the code, and nothing may be left behind in caches, backups
or the index.

## Testing
- Unit: what is due and when, also across a clock change or a phone that was off.
- CI: set it from both clients, let it run out with a short time, and search the
  store's files for the text, as the session test does already.

## Not included
A time per message, and photos that open once. The first would need every app to
take part; the second promises more than it can hold.

## Alternatives
Clean up on this phone only ("Delete messages older than…"). Honest, simple and
independent of the homeserver, but the other side keeps everything.

## Open questions
- Does the SDK remove expired messages from its store itself, or only say what
  applies?
- Which homeservers offer it? Synapse's documentation has called its own support
  experimental and off by default; what current versions do wasn't confirmed.
- May everyone change it, or only admins, in a group?
