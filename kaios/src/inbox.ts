// Which chats are in the inbox, which in the archive, and which in neither: the Android app's rules
// (ConversationListManagement.kt, RoomMarks.kt, MovedRooms.kt and Snooze.kt), read from the SDK's rooms.

import { type AccountDataEvents, EventType, type MatrixClient, type Room } from "matrix-js-sdk";

import { bridgeOf, encrypted } from "./chats.ts";
import { recency } from "./recency.ts";
import { conversationState, INBOX_DONE_EVENT_TYPE, LABELS_EVENT_TYPE, snoozed } from "./rules/marks.ts";
import { isBeeper } from "./rules/servers.ts";

export interface Entry {
  room: Room;
  archived: boolean;
  pinned: boolean;
  /** When the newest message was sent; what the list is ordered by. */
  at: number;
  /** No message of the chat is here to say when. */
  unsure: boolean;
}

// The SDK types only the specification's account data.
const accountData = (client: MatrixClient, type: string): Record<string, any> | undefined =>
  client.getAccountData(type as keyof AccountDataEvents)?.getContent() as Record<string, any> | undefined;

/** Whether Beeper's own marks count. A test of them against another server says so in storage. */
export function beeperAccount(client: MatrixClient): boolean {
  return isBeeper(client.getHomeserverUrl()) || localStorage.getItem("samtal.test.beeper") !== null;
}

/** A closed room whose successor this account is in: only that one is listed. */
function replaced(client: MatrixClient, room: Room): boolean {
  const seen = new Set([room.roomId]);
  let at = room;
  for (;;) {
    const to = at.currentState.getStateEvents("m.room.tombstone", "")?.getContent().replacement_room;
    const next = typeof to === "string" ? client.getRoom(to) : null;
    // Whoever may close a room chooses where it points: it counts only when the new one names the old one too,
    // and is no less private.
    const from = next?.currentState.getStateEvents("m.room.create", "")?.getContent().predecessor?.room_id;
    if (!next || next.getMyMembership() !== "join" || from !== at.roomId || (encrypted(at) && !encrypted(next))) {
      return seen.size > 1;
    }
    // Rooms that point at each other in a circle would all be gone from the list.
    if (seen.has(next.roomId)) return false;
    seen.add(next.roomId);
    at = next;
  }
}

/** Reads what is the same for every room once, and then places each. */
export function placer(client: MatrixClient): (room: Room) => Entry | undefined {
  const beeper = beeperAccount(client);
  const labelSettings = accountData(client, LABELS_EVENT_TYPE);
  const trash = accountData(client, "dev.send.trash")?.rooms ?? {};
  const chatSettings = accountData(client, "dev.send.chats")?.rooms ?? {};
  const blocked = new Set(Object.keys(accountData(client, EventType.IgnoredUserList)?.ignored_users ?? {}));
  const direct = new Map<string, string>();
  if (blocked.size) {
    for (const [userId, rooms] of Object.entries(accountData(client, EventType.Direct) ?? {})) {
      for (const roomId of Array.isArray(rooms) ? rooms : []) direct.set(roomId, userId);
    }
  }
  const now = Date.now();

  /** A chat with one blocked person, on Matrix or on a bridge. */
  const isBlocked = (room: Room) => {
    if (!blocked.size) return false;
    const person = direct.get(room.roomId);
    if (person) return blocked.has(person);
    const bridge = bridgeOf(room);
    return bridge?.roomType === "dm" && [...blocked].some((userId) => room.getMember(userId)?.membership === "join");
  };

  return (room) => {
    if (room.getMyMembership() !== "join" || room.isSpaceRoom() || trash[room.roomId]?.trashed_at > 0) return;
    const { at, said, ask } = recency(room);
    if (snoozed(chatSettings[room.roomId], said, now)) return;
    const state = conversationState({
      tags: Object.keys(room.tags),
      labelSettings,
      done: beeper ? room.getAccountData(INBOX_DONE_EVENT_TYPE)?.getContent() : undefined,
      lastTimestampMillis: said,
    });
    if (state.hidden || isBlocked(room) || replaced(client, room)) return;
    return { room, archived: state.archived, pinned: state.pinned, at, unsure: ask };
  };
}

/** The inbox or the archive: pinned first, then by the newest message. */
export function conversations(client: MatrixClient, archived: boolean): Entry[] {
  const place = placer(client);
  const entries: Entry[] = [];
  for (const room of client.getRooms()) {
    const entry = place(room);
    if (entry && entry.archived === archived) entries.push(entry);
  }
  return entries.sort((a, b) => Number(b.pinned) - Number(a.pinned) || b.at - a.at);
}
