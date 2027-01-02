"use strict";
// Web Push for the closed app. A push holds an event ID and a room ID, nothing else (push-gateway/), so this worker
// takes the chat's name from what the page left in Cache Storage and asks the homeserver only whether it is a call.
// It can't decrypt: a message's notification says "New message".

const CACHE = "samtal.push";
const CHECK = "$samtal-push-check";
/** How long after it began a call still rings. */
const RINGS_MILLIS = 90 * 1000;
const CALL_TYPES = ["m.call.invite", "m.rtc.notification", "org.matrix.msc4075.rtc.notification", "org.matrix.msc4075.call.notify"];
const CALL_MEMBERS = ["org.matrix.msc3401.call.member", "m.call.member"];

const kept = (name) => new URL(name, self.registration.scope).href;

async function read(name) {
  const hit = await (await caches.open(CACHE)).match(kept(name));
  return hit ? hit.json() : undefined;
}

async function write(name, value) {
  await (await caches.open(CACHE)).put(kept(name), new Response(JSON.stringify(value)));
}

/** The chats' names, which the page left sealed with the key it keeps in IndexedDB (src/vault.ts). */
async function names(sealed) {
  if (!sealed) return undefined;
  try {
    const done = (request) => new Promise((resolve, reject) => {
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
    const opening = indexedDB.open("samtal.instant");
    // Not there: nothing is made here.
    opening.onupgradeneeded = () => opening.transaction.abort();
    const db = await done(opening);
    const key = await done(db.transaction("keys").objectStore("keys").get("key"));
    db.close();
    const bytes = (text) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0));
    const plain = await crypto.subtle.decrypt(
      { name: "AES-GCM", iv: bytes(sealed.iv), additionalData: new TextEncoder().encode("push") }, key, bytes(sealed.data));
    return JSON.parse(new TextDecoder().decode(plain));
  } catch {
    return undefined;
  }
}

/** A question to the homeserver; nothing when it can't be answered soon. */
async function ask(context, path) {
  try {
    const response = await fetch(context.baseUrl + "/_matrix/client/v3" + path, {
      headers: { Authorization: "Bearer " + context.accessToken },
      signal: AbortSignal.timeout(8000),
    });
    return response.ok ? await response.json() : undefined;
  } catch {
    return undefined;
  }
}

/**
 * Whether the pushed event is a call that is ringing now. In an encrypted chat the call's own notification can't be
 * read, but who is in a call is room state, which isn't encrypted: asked for a chat with one person only, as a big
 * group's whole state is too much for a phone to fetch at every message.
 */
async function isCall(context, roomId, eventId, direct) {
  const room = encodeURIComponent(roomId);
  const event = await ask(context, `/rooms/${room}/event/${encodeURIComponent(eventId)}`);
  const fresh = (one) => Date.now() - one.origin_server_ts < RINGS_MILLIS;
  if (!event || event.sender === context.userId || !fresh(event)) return false;
  if (CALL_TYPES.includes(event.type)) return true;
  // Whether this is a chat with one person is among the sealed names, opened beside this
  // fetch rather than before it: it is only needed here, so only waited for here.
  if (event.type !== "m.room.encrypted" || !(await direct)) return false;
  const state = await ask(context, `/rooms/${room}/state`);
  return Array.isArray(state) && state.some((one) =>
    CALL_MEMBERS.includes(one.type) && one.sender !== context.userId && fresh(one) && Object.keys(one.content).length > 0);
}

/** A chat that has just made a sound doesn't make another (src/alerted.ts, which shares what is kept). */
const QUIET_MILLIS = 30 * 1000;

async function mayAlert(roomId) {
  const now = Date.now();
  const all = (await read("__alerted")) ?? {};
  if (now - all[roomId] < QUIET_MILLIS) return false;
  const recent = Object.fromEntries(Object.entries(all).filter(([, at]) => now - at < QUIET_MILLIS));
  await write("__alerted", { ...recent, [roomId]: now });
  return true;
}

const windows = () => self.clients.matchAll({ type: "window", includeUncontrolled: true });

function show(title, body, tag, data, extra) {
  return self.registration.showNotification(title, { body, tag, icon: "./icon-112.png", data, ...extra });
}

/**
 * Brings the app over whatever is on the screen for a call. KaiOS lets a worker open a window only while it handles
 * a system message or a tap, so this sets an alarm for now; see the systemmessage handler.
 */
async function raise(roomId) {
  try {
    await self.navigator.b2g.alarmManager.add({ date: new Date(Date.now() + 500), data: { type: "samtal.ring", room: roomId }, ignoreTimezone: false });
  } catch {
    // Not KaiOS, or no alarms: the notification is what there is.
  }
}

async function pushed(data) {
  const roomId = data?.room_id;
  const eventId = data?.event_id;
  const [[context, state = { count: 0 }], open] = await Promise.all([
    Promise.all([read("__push_context"), read("__push_state")]),
    windows(),
  ]);
  await write("__push_state", { count: state.count + 1, at: Date.now() });
  if (eventId === CHECK) return show("Push check", "The push arrived.", "samtal.check", {});
  // A page that is alive behind may be waiting out a lost connection: something has arrived, so it tries now.
  for (const one of open) one.postMessage?.({ retry: true });
  // On screen, the app shows what arrived itself.
  if (open.some((one) => one.visibilityState === "visible")) return;
  if (!context || !roomId || !eventId) return show("Samtal", "New message", roomId || "samtal", { room: roomId });
  // Opening the sealed names and asking whether it is a call go together, not one after the
  // other: a notification waited for both in turn (modelled 50-600ms of the wait, the fetch
  // being the long half). The app on screen above still asks for neither.
  const opened = names(context.sealed);
  const calling = isCall(context, roomId, eventId, opened.then((rooms) => (rooms ?? context.rooms)?.[roomId]?.direct));
  context.rooms = (await opened) ?? context.rooms;
  const room = context.rooms?.[roomId];
  const name = room?.name || "Samtal";
  if (await calling) {
    // A page still alive behind may have rung already: its notification is not to ring a second time.
    if (!(open.length && (await self.registration.getNotifications({ tag: "call:" + roomId })).length)) {
      await show("Incoming call", name, "call:" + roomId, { room: roomId, call: true },
        { requireInteraction: true, renotify: true, vibrate: [800, 400, 800, 400, 800] });
    }
    return raise(roomId);
  }
  if (room?.quiet) return;
  // A page still alive behind has the message itself; its notification is not to be written over.
  if (open.length && (await self.registration.getNotifications({ tag: roomId })).length) return;
  const loud = await mayAlert(roomId);
  return show(name, "New message", roomId, { room: roomId, event: eventId }, { renotify: loud, silent: !loud });
}

self.addEventListener("push", (event) => {
  let data;
  try {
    data = event.data?.json();
  } catch {
    data = undefined;
  }
  event.waitUntil(pushed(data));
});

self.addEventListener("systemmessage", (event) => {
  if (event.name !== "alarm") return;
  let data = event.data?.json ? event.data.json() : event.data;
  data = data?.data ?? data;
  if (data?.type !== "samtal.ring") return;
  event.waitUntil(windows().then(async (open) => {
    if (open.length) return open[0].focus();
    const url = "./index.html#room=" + encodeURIComponent(data.room);
    try {
      // KaiOS's way to put a window over the lock screen and other apps.
      return await self.clients.openWindow(url, { disposition: "attention" });
    } catch {
      return self.clients.openWindow(url);
    }
  }));
});

/**
 * Makes the subscription again when the browser or KaiOS has dropped it (KaiOS does after an unclean restart) and
 * gives the homeserver the new one, without the app being opened.
 */
async function resubscribe() {
  const context = await read("__push_context");
  if (!context?.pusher || (await self.registration.pushManager.getSubscription())) return;
  const subscription = await self.registration.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: context.vapid });
  const { endpoint, keys } = subscription.toJSON();
  const pusher = { ...context.pusher, pushkey: endpoint, data: { ...context.pusher.data, default_payload: keys } };
  const response = await fetch(context.baseUrl + "/_matrix/client/v3/pushers/set", {
    method: "POST",
    headers: { Authorization: "Bearer " + context.accessToken, "Content-Type": "application/json" },
    body: JSON.stringify(pusher),
  });
  if (response.ok) await write("__push_context", { ...context, pusher });
}

self.addEventListener("pushsubscriptionchange", (event) => event.waitUntil(resubscribe().catch(() => {})));
self.addEventListener("activate", (event) => event.waitUntil(resubscribe().catch(() => {})));
