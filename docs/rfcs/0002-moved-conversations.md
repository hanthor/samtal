# RFC 0002: Follow a conversation that moved

**Status:** Built (`MovedRooms.kt`) · **Size:** S · **Needs:** nothing

## The problem
Matrix rooms get "upgraded": the old room closes and a new one takes its place.
In Send the old one just goes quiet, writing there fails, and the new one may
turn up as an unrelated conversation with an empty history, unpinned and
unmuted.

## What Send would do
- In the old conversation, a card in place of the composer: "This conversation
  has moved", with **Go to the new one**, which joins it if needed.
- In the new one, a line at the top: "Earlier messages are in the old
  conversation", which opens it.
- The list shows only the new one. Your pin, mute, theme, labels and draft come
  along.

## How
`Room.successorRoom()` and `Room.predecessorRoom()` in the SDK that Send pins
give the room ID, and for the successor a reason (checked in its classes). Joining
goes through `joinRoomByIdOrAlias` with the old room's servers.

## Privacy and safety
Whoever may close a room chooses where it points. So Send never joins by itself,
and doesn't open the new conversation if it isn't encrypted while the old one
was. The old one leaves the list only if the new one names it as its predecessor.

## Testing
- Unit: which of the two the list shows, what is carried over, chains of moves.
- CI: Synapse can upgrade a room, so the whole way can run there.

## Not included
Upgrading rooms from Send, and joining both histories into one.

## Alternatives
Only the card, without carrying settings over. A smaller step, and a good first
one.

## Open questions
- What if the new room can only be joined by invitation, and none has come?
  Built: Send says that an invitation is needed. One that came is accepted.
