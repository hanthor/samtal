# Push gateway

Brings a homeserver's pushes to phones through Google Play services, encrypted.

    homeserver ──room and event ID──▶ this gateway ──encrypted──▶ Google ──▶ phone

Google's Web Push server takes only messages that are encrypted for the phone
(RFC 8291) and signed with the key the phone registered with (RFC 8292, "VAPID").
Homeservers do neither, so this [Cloudflare Worker](https://developers.cloudflare.com/workers/)
does it for them. There is no Firebase project and no Google account behind it.

- It speaks the [Matrix Push Gateway API](https://spec.matrix.org/latest/push-gateway-api/)
  at `/_matrix/push/v1/notify`.
- It keeps no data. The phone's public key comes with each push, as the pusher's
  `default_payload`. Failures are logged without IDs, tokens or
  addresses: the status Google answered with, or which part of a registration is
  unusable.
- It pushes to `fcm.googleapis.com` (Android), Mozilla's
  `updates.push.services.mozilla.com`, and KaiOS's `push.kaiostech.com` and
  `notification.kaiostech.com` (the KaiOS app, `../kaios/`) and nowhere else.
  Only subscriptions made for its own key work. KaiOS's servers are sent the
  older `aesgcm` encryption.
- `GET` and `POST` answer with `Access-Control-Allow-Origin: *`, for the KaiOS
  app, which asks for the key and can send itself a test push.
- It passes on the two IDs and nothing else the homeserver may have sent. Pushes
  that only change an unread count are dropped.

UnifiedPush distributors such as ntfy don't use it.

## Test

`node --test` (Node 22 or later, no packages to install).

## Run your own

1. Make a key pair. The first line is the private key, the second the public one:

       node -e 'const {subtle}=crypto;subtle.generateKey({name:"ECDSA",namedCurve:"P-256"},true,["sign"]).then(async k=>{console.log(JSON.stringify(await subtle.exportKey("jwk",k.privateKey)));console.log(Buffer.from(await subtle.exportKey("raw",k.publicKey)).toString("base64url"))})'

2. Set `CONTACT` in `wrangler.jsonc` to a page or address of yours, then
   `npx wrangler deploy` and `npx wrangler secret put VAPID_KEY` with the private key.
3. Build Send with `SEND_PUSH_GATEWAY=https://<your host>/_matrix/push/v1/notify`
   and `SEND_PUSH_VAPID=<public key>`. `GET` on the gateway's address shows the
   public key it uses. The release workflow takes the address from the repository
   variable `SEND_PUSH_GATEWAY` and asks the gateway for the key itself.

With another key, phones have to register again: they do when Send is updated to
a build with the new public key and opened.
