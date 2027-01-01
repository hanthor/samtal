// The call screens: ringing, and in a call. The call itself is call.ts, loaded when first needed.

import { type MatrixClient, type MatrixEvent, MatrixEventEvent, type Room, RoomEvent } from "matrix-js-sdk";
import { MatrixRTCSessionEvent } from "matrix-js-sdk/lib/matrixrtc";

import type { Call } from "./call.ts";
import { ringing } from "./call-audio.ts";
import { callable, callSession, DECLINE_TYPE, DECLINE_TYPES, type Ring, ringOf } from "./call-rules.ts";
import { nameOf } from "./chats.ts";
import { isRestoring } from "./window.ts";
import { el, isShowing, labels, type Screen, show } from "./ui.ts";

export interface Host {
  /** Called before a call screen takes over; returns what brings the current screen back. */
  takeOver: () => () => void;
}

let busy = false;
/** Whether a call, or a ring, has the screen. */
export const inCall = () => busy;
let hang = () => {};
/** Ends the call or the ring that has the screen, if one has. */
export const hangUp = () => busy && hang();

let host: Host;

const clock = (millis: number) => `${Math.floor(millis / 60_000)}:${String(Math.floor(millis / 1000) % 60).padStart(2, "0")}`;

export async function placeCall(client: MatrixClient, room: Room, video: boolean, restore = host.takeOver()): Promise<void> {
  busy = true;
  const name = nameOf(client, room);
  const status = el("p", { className: "note" }, "Starting…");
  const note = el("p", { className: "note error" });
  const stage = el("div", { className: "stage" });
  let call: Call | undefined;
  let tick: number | undefined;
  let over = false;

  const leave = () => {
    if (over) return;
    over = true;
    busy = false;
    clearInterval(tick);
    call?.end();
    restore();
  };
  hang = leave;
  const screen: Screen = {
    title: name,
    // Back must neither close the app nor lose the call behind another screen.
    back: () => {},
    get left() {
      if (!call) return undefined;
      const { speaker } = call.view;
      return { label: speaker ? "Earpiece" : "Speaker", run: () => void call?.setSpeaker(!speaker) };
    },
    get ok() {
      if (!call) return undefined;
      const { muted } = call.view;
      return { label: muted ? "Unmute" : "Mute", run: () => void call?.setMuted(!muted) };
    },
    right: { label: "End", run: leave },
    end: { label: "End", run: leave },
    render: (root) => root.append(stage, status, note),
  };
  const videos = new Map<object, HTMLMediaElement>();
  const draw = () => {
    if (!call || over) return;
    const view = call.view;
    status.textContent =
      view.phase === "starting" ? "Starting…"
      : view.phase === "waiting" ? "Calling…"
      : view.phase === "connected" ? `${clock(Date.now() - view.since!)}${view.muted ? " · Muted" : ""}`
      : "Call ended";
    note.textContent = view.note;
    status.dataset.phase = view.phase;
    status.dataset.level = String(view.level);
    for (const [track, element] of videos) {
      if (!view.videos.some((v) => v.track === track)) {
        element.remove();
        videos.delete(track);
      }
    }
    for (const { track, own } of view.videos) {
      if (videos.has(track)) continue;
      const element = track.attach() as HTMLVideoElement;
      element.muted = true;
      element.className = own ? "own" : "theirs";
      videos.set(track, element);
      stage.append(element);
    }
    if (isShowing(screen)) labels();
    if (view.phase === "ended") {
      clearInterval(tick);
      // Long enough to read why.
      setTimeout(leave, view.note ? 2000 : 300);
    }
  };
  show(screen);
  try {
    const { Call } = await import("./call.ts");
    if (over) return;
    call = new Call(client, room, video);
    call.onChange = draw;
    tick = window.setInterval(draw, 1000);
    draw();
    await call.start();
  } catch (error) {
    note.textContent = error instanceof Error ? error.message : String(error);
  }
}

/** Voice or video, for a chat where a call can reach someone. */
export function callMenu(client: MatrixClient, room: Room, back: () => void): void {
  const restore = host.takeOver();
  const choose = (video: boolean) => () => void placeCall(client, room, video, restore);
  show({
    title: `Call ${nameOf(client, room)}`,
    back,
    left: { label: "Back", run: back },
    ok: { label: "Select", run: () => (document.activeElement as HTMLElement).click() },
    render: (root) =>
      root.append(
        el("button", { className: "row", onclick: choose(false) }, el("b", {}, "Voice call")),
        el("button", { className: "row", onclick: choose(true) }, el("b", {}, "Video call")),
      ),
  });
}

/**
 * The ring's notification, through the service worker where there is one: a push for the same call then finds it, or
 * is replaced by it, under one tag. public/sw.js handles a tap. Without a worker, returns the page's own.
 */
async function post(title: string, options: NotificationOptions & { tag: string }, roomId: string): Promise<Notification | undefined> {
  if (navigator.serviceWorker?.controller) {
    const worker = await navigator.serviceWorker.ready;
    await worker.showNotification(title, { ...options, data: { room: roomId, call: true } });
    return;
  }
  const note = new Notification(title, options);
  note.onclick = () => window.focus();
  return note;
}

/** Takes away a call's notification, whether the page or a push (public/push-sw.js) showed it. */
function unpost(tag: string): void {
  void navigator.serviceWorker?.getRegistration()
    .then((worker) => worker?.getNotifications({ tag }))
    .then((all) => all?.forEach((one) => one.close()));
}

function incoming(client: MatrixClient, ring: Ring): void {
  const room = client.getRoom(ring.roomId)!;
  const restore = host.takeOver();
  busy = true;
  const name = nameOf(client, room);
  const session = callSession(client, room);
  const stopRing = ringing("incoming");
  let over = false;
  let note: Notification | undefined;
  const tag = `call:${room.roomId}`;
  const unnotify = () => {
    note?.close();
    unpost(tag);
  };

  const stop = () => {
    if (over) return false;
    over = true;
    busy = false;
    stopRing();
    unnotify();
    clearTimeout(expiry);
    client.off(RoomEvent.Timeline, declined);
    client.off(MatrixEventEvent.Decrypted, declined);
    void session.stop();
    return true;
  };
  const dismiss = () => stop() && restore();
  hang = dismiss;
  const answer = () => stop() && void placeCall(client, room, ring.video, restore);
  const decline = () => {
    if (!stop()) return;
    client
      .sendEvent(room.roomId, DECLINE_TYPE as never, { "m.relates_to": { rel_type: "m.reference", event_id: ring.eventId } } as never)
      .catch(() => {});
    restore();
  };
  const expiry = setTimeout(dismiss, ring.expires - Date.now());
  // Declined on another of the account's devices.
  const declined = (event: MatrixEvent) => {
    if (DECLINE_TYPES.includes(event.getType()) && event.getSender() === client.getUserId()
      && event.getContent()["m.relates_to"]?.event_id === ring.eventId) dismiss();
  };
  client.on(RoomEvent.Timeline, declined);
  client.on(MatrixEventEvent.Decrypted, declined);
  let callerSeen = false;
  const members = () => {
    // Answered on another device, or the caller gave up.
    if (session.memberships.some((m) => m.userId === client.getUserId())) return dismiss();
    const caller = session.memberships.some((m) => m.userId === ring.sender);
    callerSeen ||= caller;
    if (callerSeen && !caller) dismiss();
  };
  session.on(MatrixRTCSessionEvent.MembershipsChanged, members);
  void room.loadMembersIfNeeded().then(() => session.ensureRecalculateSessionMembers()).then(() => !over && members());

  const title = ring.video ? "Video call" : "Voice call";
  show({
    title,
    back: () => {},
    left: { label: "Decline", run: decline },
    ok: { label: "Answer", run: answer },
    right: { label: "Ignore", run: dismiss },
    call: { label: "Answer", run: answer },
    end: { label: "Decline", run: decline },
    render: (root) => root.append(el("p", { className: "note caller" }, name), el("p", { className: "note" }, "is calling…")),
  });
  if (document.hidden && "Notification" in window && Notification.permission === "granted") {
    const options = { body: `Incoming ${title.toLowerCase()}`, tag, requireInteraction: true };
    void post(name, options, room.roomId).then(
      (posted) => {
        note = posted;
        // Answered or given up on while it was being shown.
        if (over) unnotify();
      },
      // Ringing has to do.
      () => {},
    );
  }
}

/** Rings for calls while the app runs, in front or behind. A closed app is rung by a push (public/push-sw.js). */
export function watchCalls(client: MatrixClient, with_: Host): void {
  host = with_;
  const seen = new Set<string>();
  const waiting = new Set<string>();
  const consider = (event: MatrixEvent) => {
    const ring = ringOf(event, client.getUserId()!);
    if (!ring || busy || seen.has(ring.eventId)) return;
    seen.add(ring.eventId);
    const room = client.getRoom(ring.roomId);
    if (room && callable(room)) incoming(client, ring);
  };
  client.on(RoomEvent.Timeline, (event, _room, toStart, _removed, data) => {
    if (toStart || !data.liveEvent || isRestoring(event.getRoomId())) return;
    if (event.getType() === "m.room.encrypted" && !event.isDecryptionFailure()) waiting.add(event.getId()!);
    else consider(event);
  });
  client.on(MatrixEventEvent.Decrypted, (event) => {
    if (waiting.delete(event.getId()!)) consider(event);
  });
}
