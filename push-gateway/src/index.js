// Send's push gateway: takes a homeserver's push (Matrix Push Gateway API), encrypts it for the phone and hands it to
// Google's Web Push server. It stores nothing and logs no IDs, tokens or addresses.
import { encrypt, fromBase64Url, publicKey, vapidHeader } from "./webpush.js";

const PATH = "/_matrix/push/v1/notify";
const PUSH_SERVER = "https://fcm.googleapis.com";
const ENDPOINT = /^https:\/\/fcm\.googleapis\.com\/fcm\/send\/[\w:%-]{1,480}$/;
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

/** `test` alone would take a list of one address for the address. */
const isEndpoint = (pushkey) => typeof pushkey === "string" && ENDPOINT.test(pushkey);

/** Says which part of the registration is at fault, without saying whose it is. */
function unusable(device, keys) {
  console.error(JSON.stringify({ message: "push registration unusable", endpoint: isEndpoint(device?.pushkey), keys: keys !== null }));
  return "gone";
}

/** "sent"; "gone" when this pusher can never work again; "failed" when the homeserver should try again. */
async function push(device, message, authorization) {
  const keys = phoneKeys(device);
  if (!isEndpoint(device?.pushkey) || !keys) return unusable(device, keys);
  let body;
  try {
    body = await encrypt(message, keys.p256dh, keys.auth);
  } catch {
    return unusable(device, null); // Not a point on the curve.
  }
  try {
    const response = await fetch(device.pushkey, {
      method: "POST",
      redirect: "manual",
      signal: AbortSignal.timeout(10_000),
      headers: {
        Authorization: authorization,
        "Content-Encoding": "aes128gcm",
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
  const authorization = await vapidHeader(vapidKey(env), PUSH_SERVER, env.CONTACT);
  const results = await Promise.all(devices.map((device) => push(device, message, authorization)));
  if (results.includes("failed")) return failure(502, "M_UNKNOWN", "The push server didn't take it");
  return json({ rejected: devices.filter((_, index) => results[index] === "gone").map((device) => device?.pushkey).filter((key) => typeof key === "string") });
}

export default {
  async fetch(request, env) {
    if (new URL(request.url).pathname !== PATH) return failure(404, "M_UNRECOGNIZED", "Not found");
    if (request.method === "GET") {
      // How UnifiedPush recognises a Matrix gateway, and the key that an app has to register with.
      return json({ unifiedpush: { gateway: "matrix" }, vapid: publicKey(vapidKey(env)) });
    }
    if (request.method !== "POST") return failure(405, "M_UNRECOGNIZED", "Method not allowed");
    return notify(request, env);
  },
};
