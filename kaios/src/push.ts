// Web Push, so that a closed app hears of new messages and calls. The homeserver sends an event ID and a room ID to
// push-gateway/, which encrypts them for this phone; public/push-sw.js shows the notification. Built with
// VITE_PUSH_GATEWAY=https://<gateway>/_matrix/push/v1/notify, without which no pusher is registered.

import { ClientEvent, type MatrixClient, RoomEvent, SyncState } from "matrix-js-sdk";

import { breathe } from "./breathe.ts";
import { nameOf } from "./chats.ts";
import { savedSession } from "./matrix.ts";
import { notificationState } from "./notify.ts";
import { allowNotification, LABELS_EVENT_TYPE, MUTE_EVENT_TYPE } from "./rules/marks.ts";
import { seal } from "./vault.ts";
import { coldRooms, isRestoring } from "./window.ts";

const APP_ID = "io.github.hanthor.samtal.kaios";
const CACHE = "samtal.push";
const CHECK = "$samtal-push-check";

/** The setting in localStorage is for tests, and for trying a gateway without building again. */
export const gatewayUrl = (): string =>
  localStorage.getItem("samtal.push.gateway") ?? (import.meta.env.VITE_PUSH_GATEWAY as string | undefined) ?? "";

export const supported = () => "serviceWorker" in navigator && "PushManager" in window;

const kept = (name: string) => new URL(name, location.href).href;

async function read<T>(name: string): Promise<T | undefined> {
  const hit = await (await caches.open(CACHE)).match(kept(name));
  return hit?.json() as Promise<T> | undefined;
}

async function registration(): Promise<ServiceWorkerRegistration> {
  await navigator.serviceWorker.register("./sw.js");
  return navigator.serviceWorker.ready;
}

/** The gateway's key, which the subscription is made with so that only the gateway can push to it. */
async function gatewayKey(gateway: string): Promise<string> {
  const response = await fetch(gateway);
  const key = response.ok ? (await response.json()).vapid : undefined;
  if (typeof key !== "string") throw new Error("The gateway gave no key.");
  return key;
}

const base64Url = (bytes: ArrayBuffer) =>
  btoa(String.fromCharCode(...new Uint8Array(bytes))).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");

/** The subscription made with this key (or with none), made anew if the one there is was made with another. */
async function subscription(vapid: string | undefined, anew = false): Promise<PushSubscription> {
  const { pushManager } = await registration();
  const old = await pushManager.getSubscription();
  const oldKey = old?.options.applicationServerKey;
  if (old && !anew && (vapid === undefined || (oldKey && base64Url(oldKey) === vapid))) return old;
  await old?.unsubscribe();
  // A push service that never answers must not hang the caller.
  return Promise.race([
    pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: vapid }),
    new Promise<never>((_, reject) => setTimeout(() => reject(new Error("The push service did not answer.")), 30_000)),
  ]);
}

function payload(push: PushSubscription): { endpoint: string; keys: Record<string, string> } {
  const { endpoint, keys } = push.toJSON();
  return { endpoint: endpoint!, keys: keys! };
}

/**
 * What the worker needs while the app is closed: who to ask, and what the chats are called.
 * Every chat there is, made or cold, so on a big account this walks thousands: the label
 * settings and the clock are read once for the walk, not once a chat, and it gives the keys a
 * turn every stretch of chats rather than awaiting between each pair. One walk at a time: a
 * sync asking again while one runs is answered by one more walk after it, not by walks piling
 * up over each other, each sealing and writing the same names.
 */
let keeping: Promise<void> | undefined;
let keepAgain: [MatrixClient, object, string] | undefined;

function keep(client: MatrixClient, pusher: object, vapid: string): Promise<void> {
  if (keeping) {
    keepAgain = [client, pusher, vapid];
    return keeping;
  }
  keeping = writeKept(client, pusher, vapid).finally(() => {
    keeping = undefined;
    const again = keepAgain;
    keepAgain = undefined;
    if (again) void keep(...again);
  });
  return keeping;
}

async function writeKept(client: MatrixClient, pusher: object, vapid: string): Promise<void> {
  const session = savedSession();
  if (!session) return;
  // The SDK types only the specification's account data.
  const labelSettings = client
    .getAccountData(LABELS_EVENT_TYPE as keyof import("matrix-js-sdk").AccountDataEvents)
    ?.getContent() as Record<string, any> | undefined;
  const now = Date.now();
  const entries: [string, object][] = [];
  let walked = 0;
  for (const room of client.getRooms()) {
    if (++walked % 64 === 0) await breathe();
    if (room.getMyMembership() !== "join") continue;
    const quiet = !allowNotification({
      tags: Object.keys(room.tags),
      labelSettings,
      mute: room.getAccountData(MUTE_EVENT_TYPE)?.getContent(),
      mention: false,
      now,
    });
    // Small enough to ask for its whole state: two people, and a bridge's bot.
    const direct = room.getJoinedMemberCount() <= 3;
    entries.push([room.roomId, { name: nameOf(client, room), ...(direct && { direct }), ...(quiet && { quiet }) }]);
  }
  for (const { roomId, name, direct, tags, mute } of coldRooms(client)) {
    if (++walked % 64 === 0) await breathe();
    const quiet = !allowNotification({ tags, labelSettings, mute, mention: false, now });
    entries.push([roomId, { name, ...(direct && { direct }), ...(quiet && { quiet }) }]);
  }
  // Names can be the phone's contacts': they are sealed (vault.ts), and the worker opens them.
  const sealed = await seal("push", Object.fromEntries(entries));
  const base64 = (bytes: ArrayBuffer | Uint8Array) => {
    let text = "";
    for (const byte of new Uint8Array(bytes)) text += String.fromCharCode(byte);
    return btoa(text);
  };
  const rooms = { iv: base64(sealed.iv), data: base64(sealed.data) };
  const { baseUrl, accessToken, userId } = session;
  await (await caches.open(CACHE)).put(kept("__push_context"),
    new Response(JSON.stringify({ baseUrl, accessToken, userId, vapid, pusher, sealed: rooms })));
}

/** Takes the pusher off the server and the subscription off the phone, while the session still works. */
export async function forgetPush(client: MatrixClient): Promise<void> {
  if (!supported()) return;
  const worker = await navigator.serviceWorker.getRegistration();
  const push = await worker?.pushManager.getSubscription();
  const context = await read<{ pusher?: { pushkey: string } }>("__push_context");
  const pushkey = context?.pusher?.pushkey ?? push?.endpoint;
  await caches.delete(CACHE);
  if (pushkey) await client.removePusher(pushkey, APP_ID).catch(() => {});
  await push?.unsubscribe().catch(() => {});
}

let watching: MatrixClient | undefined;
let current: { pusher: object; vapid: string } | undefined;
export let lastError = "";

/**
 * Registers this phone's pusher, or removes it when notifications are off. Run at every launch: a homeserver drops a
 * pusher whose subscription its gateway reports gone, and KaiOS drops subscriptions, neither saying so.
 */
export async function syncPush(client: MatrixClient): Promise<void> {
  const gateway = gatewayUrl();
  if (!supported() || !gateway) return;
  try {
    if (notificationState() !== "on") {
      current = undefined;
      return await forgetPush(client);
    }
    const worker = await registration();
    // KaiOS delivers the alarm that brings a call forward only to a worker that asked for alarms.
    await (worker as { systemMessageManager?: { subscribe(name: string): Promise<void> } }).systemMessageManager
      ?.subscribe("alarm").catch(() => {});
    const vapid = await gatewayKey(gateway);
    const { endpoint, keys } = payload(await subscription(vapid));
    const pusher = {
      kind: "http",
      app_id: APP_ID,
      app_display_name: "Samtal",
      device_display_name: "Samtal (KaiOS)",
      lang: "en",
      pushkey: endpoint,
      // IDs only: no sender, no name and no content leaves the homeserver.
      data: { url: gateway, format: "event_id_only", default_payload: keys },
      append: false,
    };
    const previous = (await read<{ pusher?: { pushkey: string } }>("__push_context"))?.pusher?.pushkey;
    await client.setPusher(pusher as Parameters<MatrixClient["setPusher"]>[0]);
    current = { pusher, vapid };
    await keep(client, pusher, vapid);
    if (previous && previous !== endpoint) await client.removePusher(previous, APP_ID).catch(() => {});
    lastError = "";
    watch(client);
  } catch (error) {
    // The app works without push; the check screen says what failed.
    lastError = error instanceof Error ? error.message : String(error);
  }
}

/** Keeps the chats' names and mutes up to date for the worker: when the app is put away, and when chats change. */
function watch(client: MatrixClient): void {
  if (watching === client) return;
  watching = client;
  const save = () => current && void keep(client, current.pusher, current.vapid);
  document.addEventListener("visibilitychange", () => document.hidden && save());
  client.on(RoomEvent.MyMembership, (room) => isRestoring(room.roomId) || save());
  client.on(ClientEvent.Sync, (state, previous) => state === SyncState.Syncing && previous !== SyncState.Syncing && save());
}

function service(host: string): string {
  if (/(^|\.)kaiostech\.com$/.test(host)) {
    return "KaiOS's own service. Others have seen it accept pushes for sideloaded apps and deliver none: send a test.";
  }
  if (/(^|\.)mozilla\.com$/.test(host)) return "Mozilla's service.";
  return "Not a service this app knows; the gateway may refuse it.";
}

/** The diagnostic's lines. It never shows the whole endpoint: whoever has it and the keys can wake the phone. */
export async function checkPush(client: MatrixClient | undefined, anew = false): Promise<string[]> {
  if (!supported()) return ["No Web Push here: " + ("serviceWorker" in navigator ? "no PushManager." : "no service worker.")];
  const lines: string[] = [];
  if ("Notification" in window && Notification.permission === "default") await Notification.requestPermission();
  lines.push(`Notifications: ${"Notification" in window ? Notification.permission : "none"}`);
  const gateway = gatewayUrl();
  try {
    let vapid: string | undefined;
    if (gateway) {
      vapid = await gatewayKey(gateway).catch(() => undefined);
      lines.push(`Gateway: ${new URL(gateway).host}${vapid ? "" : " (not reachable)"}`);
    } else {
      lines.push("Gateway: none built in");
    }
    const push = await subscription(vapid, anew);
    const host = new URL(push.endpoint).host;
    lines.push("Subscribed: yes", `Push service: ${host}`, service(host));
    if (client) {
      // A new subscription needs a new pusher.
      if (anew) await syncPush(client);
      const { pushers } = await client.getPushers();
      lines.push(`Server has this pusher: ${pushers.some((one) => one.pushkey === push.endpoint) ? "yes" : "no"}`);
    }
  } catch (error) {
    lines.push(`Subscribed: no. ${error instanceof Error ? `${error.name}: ${error.message}` : String(error)}`);
  }
  const received = await read<{ count: number; at: number }>("__push_state");
  lines.push(received ? `Pushes received: ${received.count}, last ${new Date(received.at).toLocaleTimeString()}` : "Pushes received: 0");
  if (lastError) lines.push(`Last error: ${lastError}`);
  return lines;
}

/** Asks the gateway to push to this phone, as a homeserver would: whether it arrives is the answer that matters. */
export async function testPush(): Promise<string> {
  const gateway = gatewayUrl();
  if (!gateway) return "No gateway built in.";
  const push = await subscription(await gatewayKey(gateway));
  const { endpoint, keys } = payload(push);
  const response = await fetch(gateway, {
    method: "POST",
    // As text, so that the browser doesn't ask the gateway's permission first.
    headers: { "Content-Type": "text/plain" },
    body: JSON.stringify({ notification: { event_id: CHECK, room_id: "!samtal-push-check", devices: [{ app_id: APP_ID, pushkey: endpoint, data: { default_payload: keys } }] } }),
  });
  if (!response.ok) return `The gateway answered ${response.status}.`;
  return (await response.json()).rejected?.length
    ? "The gateway can't push to this subscription."
    : "Sent. A \"Push check\" notification should appear within a minute.";
}
