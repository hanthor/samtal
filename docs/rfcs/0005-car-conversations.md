# RFC 0005: Conversations on the car's screen

**Status:** Proposed, waiting for Google Play · **Size:** L · **Needs:** Android Auto notifications tried in a car

## The problem
In the car, Send is a stream of notifications: a message that comes in is read
out and can be answered by voice. Once it is gone you can't go back to it, hear
the one before, or write to someone first.

## What Send would do
- An app on the car's screen with the newest conversations, unread ones first.
- Choosing one reads out what is new and offers Reply, Mark as read and Call.
- Nothing to read while driving: the car decides what is shown and speaks the
  rest.

## How
Google calls this templated messaging: a `CarAppService` in the messaging
category from the Car App Library, with `ConversationItem`s, which need Car API
level 7. The notifications that Send has already are a requirement for it. Calls
go through Android's Telecom service today and need nothing more.

Rooms, sending and read receipts come from the repository, started without a
screen as notification replies do now.

## Privacy and safety
- Whoever is in the car hears and sees it. App lock (issue 148) has to hold here
  too: with it on, names and texts stay hidden until the phone is unlocked.
- The Car App Library is a new dependency from Google. It doesn't need Play
  services, which has to be confirmed.

## Testing
- Unit: the library's testing part checks each screen without a car.
- CI: no car there. The Desktop Head Unit needs a computer and a phone.
- A car, before it is called finished.

## Not included
Pictures, reactions, long histories, and Android Automotive (cars with Android
built in).

## Alternatives
Stay with notifications. They cover most of what is safe to do at the wheel,
which is why this can wait.

## Open questions
- Google's guide said that such apps may only go to closed test tracks on Play
  when this was written, so a store release has to wait. Does Android Auto show
  an app installed through Obtainium at all without its developer setting?

Sources: [templated messaging](https://developer.android.com/training/cars/communication/templated-messaging),
[notification messaging](https://developer.android.com/training/cars/communication/notification-messaging).
