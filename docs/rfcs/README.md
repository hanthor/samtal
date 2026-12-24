# RFCs

Ideas for Send, written down before anyone builds them. An RFC says what
somebody can't do today, what Send would do about it, what it costs, and what
isn't known yet.

| RFC | Idea | Size | Status |
|---|---|---|---|
| [0001](0001-albums.md) | Albums: several photos in one message | M | Proposed |
| [0002](0002-moved-conversations.md) | Follow a conversation that moved | S | Built |
| [0003](0003-disappearing-messages.md) | Messages that don't stay | L | Proposed |
| [0004](0004-status.md) | A status by your name | S | Proposed |
| [0005](0005-car-conversations.md) | Conversations on the car's screen | L | Proposed, waiting for Google Play |
| [0006](0006-set-up-another-device.md) | Set up another device from this one | M | Built (showing a code) |
| [0007](0007-send-in-contacts.md) | Send in your contacts | M | Built (step 1) |

Sizes: S is days, M a week or two, L more than that.

## How it goes

1. **Proposed.** Copy [the template](0000-template.md) to the next free number,
   add it to the table and open a pull request. Merging it means the idea is
   worth keeping, not that it will be built.
2. **Accepted.** The maintainer says so, on the pull request or later. It then
   gets an issue and a place in the [roadmap](../../ROADMAP.md).
3. **Built** or **Declined**, with a line saying where or why. Declined RFCs
   stay, so that the same idea needn't be argued twice.

Nothing is built from an RFC that is only proposed.

## What makes a good one

- It starts from something a person runs into, not from an API.
- It isn't in the roadmap, the issues or another RFC already.
- It says what was checked (the SDK's classes, a specification, a phone) and
  what was not.
- It keeps to what Send is: messages stay on the phone and the homeserver, no
  new services without asking, and it looks as if Google Messages had it.
