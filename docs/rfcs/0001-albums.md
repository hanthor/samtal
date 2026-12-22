# RFC 0001: Albums, several photos in one message

**Status:** Proposed · **Size:** M · **Needs:** nothing

## The problem
Ten holiday photos arrive as ten messages: ten bubbles, up to ten
notifications, and an answer or reaction belongs to one of them. When another
app does send an album, Send shows its caption and "Album with 3 items that Send
can't show".

## What Send would do
- Show an album as one bubble with a grid: two side by side, up to four tiles,
  "+6" on the last one. Tapping opens the viewer, and swiping goes through that
  album.
- Picking several photos and videos sends one album with one caption, one
  progress and one "Not sent".
- Reply, react, star, forward and delete act on the album as a whole.
- The conversation list and notifications say "10 photos".

## How
The Rust SDK that Send pins (26.12.17) has both directions, checked in its
classes: `Timeline.sendGallery(GalleryUploadParameters, List<GalleryItemInfo>)`
with a caption and a reply, and `MessageType.Gallery` with its items when
reading. Sending can reuse the compression and thumbnails of single attachments,
and the grid the tiles of the media page.

## Privacy and safety
Each item is encrypted like a single attachment. The homeserver sees one event
with several uploads instead of several events.

## Testing
- Unit: grid layouts for 1 to 20 items, wording, viewer order.
- CI: an album from Send read by the second client, and the other way round.
- A phone: scrolling past large albums.

## Not included
Adding to or removing from an album that was sent.

## Alternatives
Group neighbouring photos on screen only. That looks similar and works with
every app, but replies, reactions and notifications stay separate.

## Open questions
- **What do people on other apps see?** If common apps don't show albums, their
  users would get nothing but a caption. Showing albums can come first; sending
  them has to wait until this is checked app by app, or be a choice.
