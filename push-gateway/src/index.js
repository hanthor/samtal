// Send's push gateway: takes a homeserver's push (Matrix Push Gateway API), encrypts it for the phone and hands it to
// the Web Push server the phone subscribed at: Google's (Android), or Mozilla's or KaiOS's (the KaiOS app). It stores nothing and logs no IDs, tokens or addresses.
import { encrypt, encryptAesgcm, fromBase64Url, publicKey, toBase64Url, vapidHeader } from "./webpush.js";

const PATH = "/_matrix/push/v1/notify";
// The only places a push is ever sent: the pushkey is whatever a client registered, so anything else would let the
// gateway be pointed at any address. Each with the paths its endpoints have.
const PUSH_SERVERS = [
  { host: "fcm.googleapis.com", path: /^\/fcm\/send\/[\w:%-]{1,480}$/ },
  { host: "updates.push.services.mozilla.com", path: /^\/wpush\/v[12]\/[\w=-]{1,480}$/ },
  // KaiOS's, on 443 or 8443. Its older service takes only the older encryption, which KaiOS's Gecko reads on all
  // versions.
  { host: "push.kaiostech.com", port: "8443", path: /^\/wpush\/v[12]\/[\w=-]{1,480}$/, aesgcm: true },
  { host: "notification.kaiostech.com", port: "8443", path: /^\/wpush\/v[12]\/[\w=-]{1,480}$/, aesgcm: true },
];
const MAX_BODY = 64 * 1024;
const MAX_DEVICES = 20;
const DAY = 24 * 3600;

const json = (value, status = 200) => Response.json(value, { status });

// The gateway's own key, parsed once while the worker stays warm; a changed secret parses afresh.
let ownKey = null;
function vapidKey(env) {
  if (ownKey?.text !== env.VAPID_KEY) ownKey = { text: env.VAPID_KEY, jwk: JSON.parse(env.VAPID_KEY) };
  return ownKey.jwk;
}
const failure = (status, errcode, error) => json({ errcode, error }, status);

/** The body as JSON; null when it is too long or isn't JSON. */
async function readJson(request) {
  if (!request.body) return null;
  const chunks = [];
  let length = 0;
  for await (const chunk of request.body) {
    length += chunk.length;
    if (length > MAX_BODY) return null;
    chunks.push(chunk);
  }
  try {
    return JSON.parse(await new Blob(chunks).text());
  } catch {
    return null;
  }
}

/** The phone's Web Push keys, which Send registers with its pusher as `default_payload`. */
function phoneKeys(device) {
  try {
    const { p256dh, auth } = device.data.default_payload;
    const keys = { p256dh: fromBase64Url(p256dh), auth: fromBase64Url(auth) };
    return keys.p256dh.length === 65 && keys.p256dh[0] === 4 && keys.auth.length === 16 ? keys : null;
  } catch {
    return null;
  }
}

/** The push server a pushkey is an endpoint of, with its origin; null for any other address. */
function pushServer(pushkey, env) {
  // `URL` would take a list of one address for the address.
  if (typeof pushkey !== "string" || pushkey.length > 512 || /[?#@\\\s]/.test(pushkey)) return null;
  let url;
  try {
    url = new URL(pushkey);
  } catch {
    return null;
  }
  // As written, so that nothing the parser would tidy away (a "..", another spelling of the host) gets through.
  if (url.href !== pushkey) return null;
  // For tests against a push server of their own (never set on a deployed gateway).
  if (env.TEST_PUSH_ORIGIN && url.origin === env.TEST_PUSH_ORIGIN) return { origin: url.origin, aesgcm: !!env.TEST_PUSH_AESGCM };
  const server = PUSH_SERVERS.find((one) => one.host === url.hostname && (url.port === "" || url.port === one.port));
  return url.protocol === "https:" && server?.path.test(url.pathname) ? { origin: url.origin, aesgcm: server.aesgcm } : null;
}

/** Says which part of the registration is at fault, without saying whose it is. */
function unusable(server, keys) {
  console.error(JSON.stringify({ message: "push registration unusable", endpoint: server !== null, keys: keys !== null }));
  return "gone";
}

/** "sent"; "gone" when this pusher can never work again; "failed" when the homeserver should try again. */
async function push(device, message, env) {
  const keys = phoneKeys(device);
  const server = pushServer(device?.pushkey, env);
  if (!server || !keys) return unusable(server, keys);
  const authorization = await vapidHeader(vapidKey(env), server.origin, env.CONTACT);
  let body;
  let coding = { "Content-Encoding": "aes128gcm" };
  try {
    if (server.aesgcm) {
      const sealed = await encryptAesgcm(message, keys.p256dh, keys.auth);
      body = sealed.body;
      // The older draft's headers: the salt and the sender's key beside the body, and VAPID's key on its own.
      const [, token, vapid] = /^vapid t=([^,]+), k=(.+)$/.exec(authorization);
      coding = {
        "Content-Encoding": "aesgcm",
        Encryption: `salt=${toBase64Url(sealed.salt)}`,
        "Crypto-Key": `dh=${toBase64Url(sealed.sender)};p256ecdsa=${vapid}`,
        Authorization: `WebPush ${token}`,
      };
    } else {
      body = await encrypt(message, keys.p256dh, keys.auth);
    }
  } catch {
    return unusable(server, null); // Not a point on the curve.
  }
  try {
    const response = await fetch(device.pushkey, {
      method: "POST",
      redirect: "manual",
      signal: AbortSignal.timeout(10_000),
      headers: {
        Authorization: authorization,
        ...coding,
        "Content-Type": "application/octet-stream",
        TTL: String(DAY),
        // Wakes a phone that is dozing; Send shows a notification or a ring for it.
        Urgency: "high",
      },
      body,
    });
    await response.body?.cancel();
    if (response.ok) return "sent";
    if (response.status === 404 || response.status === 410) {
      // The homeserver drops the pusher for this, so say why. Only the status: no IDs or addresses.
      console.error(JSON.stringify({ message: "push subscription gone", status: response.status }));
      return "gone";
    }
    console.error(JSON.stringify({ message: "push refused", status: response.status }));
  } catch (error) {
    console.error(JSON.stringify({ message: "push server unreachable", error: error?.name }));
  }
  return "failed";
}

async function notify(request, env) {
  const notification = (await readJson(request))?.notification;
  const devices = notification?.devices;
  if (!Array.isArray(devices) || devices.length > MAX_DEVICES) return failure(400, "M_BAD_JSON", "Not a push notification");
  const { event_id: eventId, room_id: roomId } = notification;
  // Without an event it only updates an unread count, which isn't worth waking a phone for.
  if (typeof eventId !== "string" || typeof roomId !== "string") return json({ rejected: [] });
  // Only what Send needs to fetch the message itself, whatever else the homeserver sent along.
  const message = new TextEncoder().encode(JSON.stringify({ event_id: eventId, room_id: roomId }));
  if (message.length > 2000) return failure(400, "M_BAD_JSON", "IDs are too long");
  const results = await Promise.all(devices.map((device) => push(device, message, env)));
  if (results.includes("failed")) return failure(502, "M_UNKNOWN", "The push server didn't take it");
  return json({ rejected: devices.filter((_, index) => results[index] === "gone").map((device) => device?.pushkey).filter((key) => typeof key === "string") });
}

/** The KaiOS app, a web page, asks for the key and sends itself a test push; neither carries credentials. */
function forPages(response) {
  response.headers.set("Access-Control-Allow-Origin", "*");
  return response;
}

export default {
  async fetch(request, env) {
    if (new URL(request.url).pathname !== PATH) return failure(404, "M_UNRECOGNIZED", "Not found");
    if (request.method === "GET") {
      // How UnifiedPush recognises a Matrix gateway, and the key that an app has to register with.
      return forPages(json({ unifiedpush: { gateway: "matrix" }, vapid: publicKey(vapidKey(env)) }));
    }
    if (request.method !== "POST") return failure(405, "M_UNRECOGNIZED", "Method not allowed");
    return forPages(await notify(request, env));
  },
};
