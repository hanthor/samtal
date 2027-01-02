# Notifications and push

## While the app runs

`src/notify.ts` notifies about new messages, with the app in front or behind. The account's push rules say what notifies,
then Beeper's mute and the labels' settings. A chat outside both lists stays quiet, as does the chat on screen. Messages
older than a day don't notify. A tap opens the chat; reading it, here or elsewhere, takes the notification away.

A chat that made a sound in the last 30 s doesn't make another: its notification is shown again with the new text,
`silent` and without `renotify`. The page and the push worker share when each chat last did (`src/alerted.ts`). Calls are
not held back. Whether KaiOS 4 honours either option when a notification is replaced is **untested**; Gecko may not know
them.

## A closed app

    homeserver ──IDs──▶ ../push-gateway ──IDs, encrypted──▶ KaiOS's or Mozilla's push service ──▶ sw.js on the phone

```sh
VITE_PUSH_GATEWAY=https://<gateway>/_matrix/push/v1/notify npm run build
```

Without it no pusher is registered.

- At every launch, with notifications on, the app fetches the gateway's VAPID key, subscribes, and registers a pusher with
  `format: event_id_only`. The homeserver sends the event's and the room's ID: no sender, name or content.
- The worker (`public/push-sw.js`) can't decrypt. It shows the chat's name, which the app left in Cache Storage, and
  "New message". A muted chat stays quiet, and nothing is shown while the app is on screen.
- To tell a call from a message, the worker asks the homeserver about the event. For that the access token is also kept in
  Cache Storage until sign-out.
- A call rings: a notification that stays, and on KaiOS an attention window (through an alarm). In an encrypted chat a
  call is recognised from the call membership in the room's state, in chats of up to three members only. A group's
  encrypted call notifies as a message does. Opening a pushed call opens the chat: no Answer screen is shown for a call
  that rang before the app started, and the green key joins it.
- If KaiOS drops the subscription, the worker makes a new one and updates the pusher, when it gets the chance.
- Turning notifications off, or signing out, removes the pusher and the subscription.
- A notification isn't taken away when the chat is read on another device while the app is closed.

## A page that is alive but hidden

Every push also tells any open page to try its connection now (`retryImmediately()` in matrix-js-sdk), so that a sync
that is waiting longer and longer after a lost connection doesn't stay behind. This adds no timer and no wake-up: it runs
only when a push has already woken the phone, so its battery cost is a request that the app would have made a little
later. It does nothing for a page that KaiOS has frozen or killed, nor for a long-poll on a dead connection that the SDK
hasn't given up on yet. Alarms that wake the app on a schedule are **not** used: until a phone shows that the above isn't
enough, their cost (a radio wake-up each time) buys nothing.

## The gateway

`../push-gateway` must be new enough to know these push services; the change is proposed separately, in
[hanthor/samtal#337](https://github.com/hanthor/samtal/pull/337). It pushes only to allow-listed hosts: Google's,
`updates.push.services.mozilla.com`, and `push.kaiostech.com` and `notification.kaiostech.com` on port 8443. KaiOS's are
sent the older `aesgcm` encryption. See [its README](../../push-gateway/README.md).

## Push check, and which service the phone uses

**Options → Push check** (also on the first screen) shows the push service's host, whether the server has the pusher and
how many pushes have arrived. With a gateway built in, **Test push** sends one to this phone; **Renew** makes a new
subscription.

On a TCL Flip 4, subscribing works. KaiOS's default service there was `pushv2.kaiostech.com`, which is **not** in the
gateway's allow list. With [Flipfull](https://github.com/Smoked-Fish/Flipfull)'s "Mozilla Push Server" feature and a UI
restart, the phone subscribes at `updates.push.services.mozilla.com`, which is.

**Delivery to the phone has not been tested** on either service. Others report that KaiOS's service accepts pushes for
sideloaded apps and never delivers them
([signal4kaios v1.1.3](https://github.com/ambercaravalho/signal4kaios/releases/tag/v1.1.3),
[kaits on KaiOS 2.5](https://github.com/duakbas/kaits/blob/main/pushtest/README.md)).
