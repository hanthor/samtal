# RFC 0004: A status by your name

**Status:** Proposed · **Size:** S · **Needs:** a homeserver with support for it

## The problem
You are on holiday, in a meeting or driving, and people wonder why you don't
answer. Send has no way to say so except writing to everyone.

## What Send would do
- Profile → Status: an emoji and a few words, with suggestions (Away 🌴, In a
  meeting 📅, Driving 🚗) and when it ends.
- Others' status shows under their name in the conversation and in Details, and
  the emoji after the name in the list.
- "Show when I'm in a call" sets it for as long as a call lasts. Off by default.

## How
The SDK that Send pins has `Client.setUserStatus(UserStatus(emoji, text))`,
`clearUserStatus()`, `isUserStatusSupported()` and
`enableAutomaticCallStatus()` (checked in its classes, not tried). The page
doesn't show where the homeserver has no support. Send clears it at the end time
itself, so a phone that is off clears it late.

## Privacy and safety
A status is part of your profile: it isn't encrypted, and more people than you
write with may be able to read it. The page has to say that before the first one.

## Testing
- Unit: wording, end times, the page without support.
- CI: both clients see each other's status, if the Synapse used there supports it.

## Not included
"Online" and "last seen", which tell others when you use your phone.

## Alternatives
An automatic answer, sent to each person once. More visible, but it writes in
your name.

## Open questions
- Which homeservers support it today?
- Who exactly can read it?
- Should it go with Quiet hours (issue 151) by itself?
