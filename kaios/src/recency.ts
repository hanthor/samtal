// When each chat last had a message. The list is ordered by this and Beeper's done marker is held against it, so
// reactions, edits, members coming and going and other state must not move it, as they move the SDK's own time.

import { Direction, Filter, type MatrixClient, type MatrixEvent, type Room } from "matrix-js-sdk";

const KEY = "samtal.at";
/** How many chats are asked about after one launch, the busiest first, and how many at a time. */
const MOST = 200;
const AT_ONCE = 4;
/** Edits are messages too, and not every server filters by type, so more than one event is asked for. */
const EVENTS = 30;
export const TYPES = [
  "m.room.message",
  "m.room.encrypted",
  "m.sticker",
  "m.poll.start",
  "org.matrix.msc3381.poll.start",
  "m.call.invite",
  "m.rtc.notification",
  "org.matrix.msc4075.rtc.notification",
];

/** Messages and calls only. */
export const isMessage = (event: MatrixEvent): boolean =>
  TYPES.includes(event.getType()) && !event.isRelation("m.replace") && !event.isRelation("m.annotation");

/** The messages that were asked for because the ones kept of a chat had none. */
const fetched = new Map<string, MatrixEvent>();
let times: Map<string, number> | undefined;
const queued = new Set<string>();
let asked = 0;
let running = 0;

const known = () => (times ??= new Map(Object.entries(JSON.parse(localStorage.getItem(KEY) ?? "{}") as Record<string, number>)));

export const knownAt = (roomId: string): number => known().get(roomId) ?? 0;

let saving = false;
function keep(roomId: string, at: number): void {
  if ((known().get(roomId) ?? 0) >= at) return;
  known().set(roomId, at);
  if (saving) return;
  saving = true;
  setTimeout(() => {
    saving = false;
    // Signed out in the meantime: nothing is written back.
    if (localStorage.getItem("samtal.session")) {
      try {
        localStorage.setItem(KEY, JSON.stringify(Object.fromEntries(known())));
      } catch {
        // Storage is full: the chats are asked about again.
      }
    }
  }, 2000);
}

export function lastMessage(room: Room): MatrixEvent | undefined {
  const events = room.getLiveTimeline().getEvents();
  for (let i = events.length - 1; i >= 0; i--) if (isMessage(events[i])) return events[i];
  return fetched.get(room.roomId);
}

/**
 * `said`: the time of the newest message that is known of, or 0. `at`: the place in the list, which is `said`
 * where that is known. Where it isn't, `ask` says so and the place is a guess: the oldest event that is kept.
 * Unread ones say there is something newer than what is known.
 */
export function recency(room: Room): { at: number; said: number; ask: boolean } {
  const message = lastMessage(room);
  if (message) {
    keep(room.roomId, message.getTs());
    const at = Math.max(message.getTs(), 0);
    return { at, said: at, ask: false };
  }
  const before = known().get(room.roomId) ?? 0;
  if ((room.getUnreadNotificationCount() ?? 0) > 0) {
    const at = Math.max(before, room.getLastActiveTimestamp());
    return { at, said: at, ask: true };
  }
  return { at: before || (room.getLiveTimeline().getEvents()[0]?.getTs() ?? 0), said: before, ask: !before };
}

/** Asks the server for the newest message of a chat that has none here, a few chats at a time. */
export function ask(client: MatrixClient, room: Room, changed: () => void): void {
  const { roomId } = room;
  if (queued.has(roomId) || fetched.has(roomId) || asked >= MOST || running >= AT_ONCE) return;
  queued.add(roomId);
  asked++;
  running++;
  const filter = new Filter(client.getUserId()!);
  filter.setDefinition({ room: { timeline: { types: TYPES } } });
  client
    .createMessagesRequest(roomId, null, EVENTS, Direction.Backward, filter)
    .then(({ chunk }) => {
      const event = chunk.map(client.getEventMapper({ decrypt: false })).find(isMessage);
      if (!event) {
        // A chat that was read to its start and has no message goes to the end.
        if (chunk.length < EVENTS) keep(roomId, 1);
        return;
      }
      fetched.set(roomId, event);
      keep(roomId, event.getTs());
    })
    .catch(() => queued.delete(roomId))
    .finally(() => {
      running--;
      changed();
    });
}
