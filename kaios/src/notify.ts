// NTF-2, NTF-3: notifications for new messages while the app runs, in front or behind. A closed app gets them by Web
// Push (push.ts, public/push-sw.js). Both are tagged with the room, so that one replaces the other.

import {
  type MatrixClient,
  type MatrixEvent,
  MatrixEventEvent,
  type Room,
  RoomEvent,
} from "matrix-js-sdk";

import { mayAlert } from "./alerted.ts";
import { botOf, isBridged, nameOf, textOf, writerOf } from "./chats.ts";
import { placer } from "./inbox.ts";
import { isMessage } from "./recency.ts";
import { allowNotification, LABELS_EVENT_TYPE, MUTE_EVENT_TYPE } from "./rules/marks.ts";
import { isRestoring } from "./window.ts";

const OFF = "samtal.notify.off";
/** What arrived longer ago than this is old news, however late this phone heard of it. */
const FRESH_MILLIS = 24 * 60 * 60 * 1000;

export type NotificationState = "on" | "off" | "blocked" | "unsupported";

export function notificationState(): NotificationState {
  if (!("Notification" in window)) return "unsupported";
  if (Notification.permission === "denied") return "blocked";
  return Notification.permission === "granted" && !localStorage.getItem(OFF) ? "on" : "off";
}

/** Turns notifications on or off. Asking for the permission has to come from a key press. */
export async function toggleNotifications(): Promise<void> {
  if (notificationState() === "on") {
    localStorage.setItem(OFF, "1");
    return;
  }
  localStorage.removeItem(OFF);
  if (Notification.permission === "default") await Notification.requestPermission();
}

/** The notifications on screen, by room: the event they are about, and how to take them away. */
const shown = new Map<string, { eventId: string; close: () => void }>();

export function dismiss(roomId: string): void {
  shown.get(roomId)?.close();
  shown.delete(roomId);
}

export function dismissAll(): void {
  for (const roomId of shown.keys()) dismiss(roomId);
}

async function post(roomId: string, eventId: string, title: string, body: string, open: () => void): Promise<void> {
  const loud = await mayAlert(roomId);
  // `renotify` and `silent` say it both ways, as engines differ in which of them they know.
  const options = { body, tag: roomId, icon: "./icon-112.png", data: { room: roomId }, renotify: loud, silent: !loud };
  // Through the service worker where there is one (the installed app): its notifications stay in KaiOS's list.
  const worker = navigator.serviceWorker?.controller ? await navigator.serviceWorker.ready : undefined;
  if (worker) {
    await worker.showNotification(title, options);
    const close = () => void worker.getNotifications({ tag: roomId }).then((all) => all.forEach((one) => one.close()));
    shown.set(roomId, { eventId, close });
  } else {
    const notification = new Notification(title, options);
    notification.onclick = () => {
      notification.close();
      window.focus();
      open();
    };
    shown.set(roomId, { eventId, close: () => notification.close() });
  }
}

export interface Watcher {
  /** The room whose chat is on the screen. */
  reading: () => string | undefined;
  open: (roomId: string) => void;
}

export function notify(client: MatrixClient, { reading, open }: Watcher): void {
  const me = client.getUserId()!;
  /** Live messages still being decrypted. */
  const waiting = new Set<string>();

  const consider = (event: MatrixEvent) => {
    const room = client.getRoom(event.getRoomId());
    const eventId = event.getId();
    if (!room || !eventId || room.getMyMembership() !== "join" || event.getSender() === me) return;
    if (!isMessage(event) || event.isRedacted() || Date.now() - event.getTs() > FRESH_MILLIS) return;
    if (room.hasUserReadEvent(me, eventId) || (!document.hidden && reading() === room.roomId)) return;
    // The account's push rules say what notifies (a muted room doesn't), then Beeper's mute and the labels.
    const actions = client.getPushActionsForEvent(event, true);
    if (!actions?.notify || !allowed(room, !!actions.tweaks?.highlight)) return;
    // What is in the trash, snoozed, blocked or hidden stays quiet.
    if (!placer(client)(room)) return;
    if (notificationState() !== "on") return;
    const bridged = isBridged(event, botOf(room));
    const { name, text } = writerOf(room, event);
    const title = nameOf(client, room);
    // NTF-3: a chat with one person goes by their name, which needn't be said twice.
    const body = name === title ? text : `${name}: ${text || textOf(event, bridged)}`;
    post(room.roomId, eventId, title, body, () => open(room.roomId)).catch(() => {});
  };

  const allowed = (room: Room, mention: boolean) =>
    allowNotification({
      tags: Object.keys(room.tags),
      // The SDK types only the specification's account data.
      labelSettings: client.getAccountData(LABELS_EVENT_TYPE as keyof import("matrix-js-sdk").AccountDataEvents)?.getContent(),
      mute: room.getAccountData(MUTE_EVENT_TYPE)?.getContent(),
      mention,
      now: Date.now(),
    });

  client.on(RoomEvent.Timeline, (event, _room, toStart, _removed, data) => {
    if (toStart || !data.liveEvent || isRestoring(event.getRoomId())) return;
    if (event.getType() === "m.room.encrypted" && !event.isDecryptionFailure()) waiting.add(event.getId()!);
    else consider(event);
  });
  client.on(MatrixEventEvent.Decrypted, (event) => {
    if (waiting.delete(event.getId()!)) consider(event);
  });
  // Read here or on another device: the notification goes.
  client.on(RoomEvent.Receipt, (_event, room) => {
    const one = shown.get(room.roomId);
    if (one && room.hasUserReadEvent(me, one.eventId)) dismiss(room.roomId);
  });
  // A click on the service worker's notification.
  navigator.serviceWorker?.addEventListener("message", (event) => {
    if (typeof event.data?.open === "string") open(event.data.open);
  });
  navigator.serviceWorker?.startMessages();
}
