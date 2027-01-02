// Only the most recent chats are made into the SDK's rooms; the others stay as the saved sync data they were, and
// are made when something needs them: scrolling that far, a search, a new event, a message waiting to be sent.
// This is on the phone's side of classic /sync, so it works where sliding sync doesn't: Beeper's leaves out every
// bridged chat (SYN-1). The SDK's store goes on keeping all of it, whether a room has been made or not.

import { type AccountDataEvents, ClientEvent, EventType, type IndexedDBStore, type MatrixClient } from "matrix-js-sdk";
import { SyncApi } from "matrix-js-sdk/lib/sync";

import { nameOf } from "./chats.ts";
import { contactName, contactVersion } from "./contacts.ts";
import { beeperAccount, conversations, type Entry, placer } from "./inbox.ts";
import { knownAt, TYPES } from "./recency.ts";
import { BRIDGE_EVENT_TYPES, type Bridge, parseBridge, saysDirect } from "./rules/bridges.ts";
import { conversationState, INBOX_DONE_EVENT_TYPE, LABELS_EVENT_TYPE, MUTE_EVENT_TYPE, snoozed } from "./rules/marks.ts";

/** How many chats of the inbox are made at a launch, and of the archive. A test asks for fewer. */
const INBOX = Number(localStorage.getItem("samtal.window")) || 80;
const ARCHIVE = Math.ceil(INBOX / 2);
/** How many more are made when the list's end is reached. */
const STEP = Math.min(40, INBOX);
const CHUNK = 20;

type Event = Record<string, any>;

/** A joined room as the store has it. */
interface Saved {
  state?: { events?: Event[] };
  state_after?: { events?: Event[] };
  timeline?: { events?: Event[] };
  account_data?: { events?: Event[] };
  unread_notifications?: { notification_count?: number };
  summary?: Record<string, any>;
}

/** What is read of a room once, without making it. */
interface Facts {
  raw: Saved;
  state: Map<string, Event>;
  tags: string[];
  done?: Event;
  mute?: Event;
  /** As recency.ts has it for a room: the place in the list, and the newest message known of. */
  at: number;
  said: number;
  space: boolean;
  successor?: string;
  /** The name as last worked out, and the contacts it was worked out with (savedName). */
  named?: { contacts: number; me: string; name: string; direct: boolean; plain: string };
}

/** The chats that haven't been made. */
const cold = new Map<string, Facts>();
/** Bumped whenever a chat is made, left, or the saved ones are read again: what places() remembers is then stale. */
let coldVersion = 0;
/** Those being made now: what they bring is old news. */
const restoring = new Set<string>();
export const isRestoring = (roomId: string | undefined): boolean => !!roomId && restoring.has(roomId);

function facts(roomId: string, raw: Saved): Facts {
  const timeline = raw.timeline?.events ?? [];
  const state = new Map<string, Event>();
  // Later ones count: the state before the timeline, what the timeline changed, and the state after it.
  for (const event of [...(raw.state?.events ?? []), ...timeline, ...(raw.state_after?.events ?? [])]) {
    if (typeof event.state_key === "string") state.set(`${event.type}\u0000${event.state_key}`, event);
  }
  const account = new Map((raw.account_data?.events ?? []).map((event) => [event.type, event.content ?? {}]));
  let message = 0;
  for (let i = timeline.length - 1; i >= 0 && !message; i--) {
    const event = timeline[i];
    const relation = event.content?.["m.relates_to"]?.rel_type;
    if (TYPES.includes(event.type) && relation !== "m.replace" && relation !== "m.annotation") message = event.origin_server_ts;
  }
  const before = knownAt(roomId);
  let at = message;
  let said = message;
  if (!message && (raw.unread_notifications?.notification_count ?? 0) > 0) {
    at = said = Math.max(before, timeline.at(-1)?.origin_server_ts ?? 0);
  } else if (!message) {
    at = before || (timeline[0]?.origin_server_ts ?? 0);
    said = before;
  }
  const successor = state.get("m.room.tombstone\u0000")?.content?.replacement_room;
  return {
    raw,
    state,
    tags: Object.keys(account.get("m.tag")?.tags ?? {}),
    done: account.get(INBOX_DONE_EVENT_TYPE),
    mute: account.get(MUTE_EVENT_TYPE),
    at,
    said,
    space: state.get("m.room.create\u0000")?.content?.type === "m.space",
    ...(typeof successor === "string" && { successor }),
  };
}

interface Place {
  id: string;
  archived: boolean;
  pinned: boolean;
  at: number;
}

/** A place whose answer can change without the cold chats or the account data changing. */
interface Checked extends Place {
  successor?: string;
  snooze?: Record<string, any>;
  said: number;
}

/**
 * The last scan of the cold chats. Only about 120 chats are made into rooms; the other thousands
 * were scanned again at every redraw, search and snapshot save (measured in Node at 2,657 cold:
 * 0.80ms a scan, 0.009ms remembered; a phone's processor is far slower). What a scan reads is
 * the cold chats themselves and three pieces of account data, each replaced whole when it
 * changes, so those are the key. The few places that also depend on the clock (a snooze running
 * out) or on a successor being joined are checked afresh each time instead of remembered.
 */
let scanned:
  | {
      cold: number;
      beeper: boolean;
      labels: Record<string, any> | undefined;
      trash: Record<string, any>;
      chats: Record<string, any>;
      settled: Place[];
      checked: Checked[];
    }
  | undefined;
const NONE: Record<string, any> = {};

/**
 * Where the inbox's rules put rooms that haven't been made (inbox.ts places those that have, which has the last
 * word: blocked people and replaced rooms are only told apart there).
 */
function places(beeper: boolean, global: (type: string) => Record<string, any> | undefined, joined: (id: string) => boolean): Place[] {
  const labelSettings = global(LABELS_EVENT_TYPE);
  const trash = global("dev.send.trash")?.rooms ?? NONE;
  const chatSettings = global("dev.send.chats")?.rooms ?? NONE;
  if (
    !scanned ||
    scanned.cold !== coldVersion ||
    scanned.beeper !== beeper ||
    scanned.labels !== labelSettings ||
    scanned.trash !== trash ||
    scanned.chats !== chatSettings
  ) {
    const settled: Place[] = [];
    const checked: Checked[] = [];
    for (const [id, one] of cold) {
      if (one.space || trash[id]?.trashed_at > 0) continue;
      const state = conversationState({
        tags: one.tags,
        labelSettings,
        done: beeper ? one.done : undefined,
        lastTimestampMillis: one.said,
      });
      if (state.hidden) continue;
      const place = { id, archived: state.archived, pinned: state.pinned, at: one.at };
      const snooze = chatSettings[id];
      if (one.successor || snooze) checked.push({ ...place, successor: one.successor, snooze, said: one.said });
      else settled.push(place);
    }
    scanned = { cold: coldVersion, beeper, labels: labelSettings, trash, chats: chatSettings, settled, checked };
  }
  const now = Date.now();
  return [
    ...scanned.settled,
    ...scanned.checked.filter((one) => !(one.successor && joined(one.successor)) && !snoozed(one.snooze, one.said, now)),
  ];
}

const order = (a: { pinned: boolean; at: number }, b: { pinned: boolean; at: number }) =>
  Number(b.pinned) - Number(a.pinned) || b.at - a.at;

const accountData = (client: MatrixClient) => (type: string) =>
  client.getAccountData(type as keyof AccountDataEvents)?.getContent() as Record<string, any> | undefined;

const coldPlaces = (client: MatrixClient, archived: boolean): Place[] =>
  places(beeperAccount(client), accountData(client), (id) => cold.has(id) || !!client.getRoom(id)).filter(
    (one) => one.archived === archived,
  );

// Making rooms. It goes through the step that makes them from the saved data at a launch, and never beside the
// processing of a sync, which waits its turn here.

let chain: Promise<unknown> = Promise.resolve();
const inTurn = <T>(run: () => Promise<T>): Promise<T> => {
  const next = chain.then(run);
  chain = next.catch(() => {});
  return next;
};

const processResponse = (SyncApi.prototype as any).processSyncResponse as (this: any, about: any, data: any) => Promise<void>;
let syncing: any;

async function make(ids: string[]): Promise<void> {
  const wanted = new Set(ids.filter((id) => cold.has(id)));
  // A closed room is told from its successor only with both there.
  for (const id of wanted) {
    const next = cold.get(id)!.successor;
    if (next && cold.has(next)) wanted.add(next);
  }
  const all = [...wanted];
  for (let i = 0; i < all.length; i += CHUNK) {
    const join: Record<string, Saved> = {};
    for (const id of all.slice(i, i + CHUNK)) {
      join[id] = structuredClone(cold.get(id)!.raw);
      restoring.add(id);
    }
    const catchingUp = syncing.catchingUp;
    try {
      const next = syncing.client.store.getSyncToken();
      await processResponse.call(syncing, { fromCache: true, nextSyncToken: next }, { next_batch: next, rooms: { join } });
      for (const id in join) cold.delete(id);
      coldVersion++;
    } finally {
      syncing.catchingUp = catchingUp;
      for (const id in join) restoring.delete(id);
    }
  }
}

(SyncApi.prototype as any).processSyncResponse = function (this: any, about: any, data: any) {
  syncing = this;
  return inTurn(async () => {
    if (!about.fromCache) {
      // What is new for a room that hasn't been made goes on top of what was saved of it.
      await make(Object.keys(data.rooms?.join ?? {}));
      for (const id of Object.keys(data.rooms?.leave ?? {})) cold.delete(id);
      coldVersion++;
    }
    await processResponse.call(this, about, data);
  });
};

/** Makes these rooms, where they haven't been. */
export function want(ids: string[]): Promise<void> {
  if (!ids.some((id) => cold.has(id))) return Promise.resolve();
  return inTurn(() => make(ids));
}

/** Has the store hand the SDK only the recent chats of what it saved. */
export function windowStore(client: MatrixClient, store: IndexedDBStore): void {
  const kept = store as any;
  const everything = kept.getSavedSync;
  // Anything wrong here, and all of it is loaded as before: the SDK would go on from its token with no rooms.
  kept.getSavedSync = () =>
    recent().catch((error) => {
      console.warn("Loading every chat:", error);
      cold.clear();
      coldVersion++;
      return everything();
    });
  const recent = async () => {
    // Not a copy: only what is handed on is copied.
    const saved = await kept.backend.getSavedSync(false);
    if (!saved) return saved;
    const join: Record<string, Saved> = saved.roomsData.join ?? {};
    cold.clear();
    coldVersion++;
    for (const [id, raw] of Object.entries(join)) cold.set(id, facts(id, raw));
    const global = new Map<string, Record<string, any>>(saved.accountData.map((event: Event) => [event.type, event.content]));
    const sorted = places(beeperAccount(client), (type) => global.get(type), (id) => cold.has(id)).sort(order);
    const first = [...sorted.filter((one) => !one.archived).slice(0, INBOX), ...sorted.filter((one) => one.archived).slice(0, ARCHIVE)];
    for (const { id } of [...first]) {
      const next = cold.get(id)!.successor;
      if (next && cold.has(next)) first.push({ ...sorted[0], id: next });
    }
    const made: Record<string, Saved> = {};
    for (const { id } of first) {
      made[id] = structuredClone(join[id]);
      cold.delete(id);
    }
    coldVersion++;
    return {
      nextBatch: saved.nextBatch,
      accountData: structuredClone(saved.accountData),
      roomsData: { ...saved.roomsData, join: made },
    };
  };
}

// What the screens list

export interface Listing {
  entries: Entry[];
  /** There are older chats than those. */
  more: boolean;
}

/** The inbox or the archive as far as it is whole: no chat is listed while a newer one hasn't been made. */
export function listing(client: MatrixClient, archived: boolean): Listing {
  const entries = conversations(client, archived);
  const rest = coldPlaces(client, archived);
  if (!rest.length) return { entries, more: false };
  const newest = rest.reduce((most, one) => (one.pinned ? most : Math.max(most, one.at)), 0);
  return { entries: entries.filter((one) => one.pinned || one.at >= newest), more: true };
}

/** The chats of the inbox that haven't been made. */
export const unmade = (client: MatrixClient): Set<string> => new Set(coldPlaces(client, false).map((one) => one.id));

/** Makes what belongs among the first `size` chats of a list. */
export function fill(client: MatrixClient, archived: boolean, size = archived ? ARCHIVE : INBOX): Promise<void> {
  const first = [
    ...conversations(client, archived).map((one) => ({ id: one.room.roomId, pinned: one.pinned, at: one.at })),
    ...coldPlaces(client, archived),
  ]
    .sort(order)
    .slice(0, size);
  return want(first.map((one) => one.id));
}

/** Lengthens a list by a screenful or so. */
export async function grow(client: MatrixClient, archived: boolean): Promise<void> {
  const before = listing(client, archived).entries.length;
  let size = before;
  do {
    size += STEP;
    await fill(client, archived, size);
  } while (listing(client, archived).more && listing(client, archived).entries.length <= before);
}

/** Marks that change which chats come first: what they bring to the top is made. */
export function watchWindow(client: MatrixClient, changed: () => void): void {
  client.on(ClientEvent.AccountData, () => {
    if (cold.size) void fill(client, false).then(changed);
  });
}

// Rooms that haven't been made, for what needs only their names

function bridge(one: Facts): Bridge | null {
  for (const type of BRIDGE_EVENT_TYPES) {
    for (const [key, event] of one.state) {
      const found = key.startsWith(`${type}\u0000`) && parseBridge(event.content, event.sender ?? null);
      if (found) return found;
    }
  }
  return null;
}

const plain = (text: string) => text.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase();

/**
 * As chats.ts names a room, from the saved data. Remembered on the chat: a search asks every cold
 * chat its name at each letter typed, and working one out walks its saved state and parses its
 * bridge (measured in Node at 2,777 names: normalizing them for a search 7.5ms, remembered
 * 0.5ms). The saved state does not change while a chat is cold; the phone's contacts can, and
 * their version is part of what is remembered.
 */
function savedName(client: MatrixClient, roomId: string, one: Facts): { name: string; direct: boolean; plain: string } {
  const me = client.getUserId()!;
  const contacts = contactVersion();
  if (one.named?.contacts === contacts && one.named.me === me) return one.named;
  const across = bridge(one);
  const member = (userId: string): string =>
    contactName(userId) ?? one.state.get(`${EventType.RoomMember}\u0000${userId}`)?.content?.displayname ?? userId;
  const others: string[] = [];
  for (const [key, event] of one.state) {
    const userId = key.slice(EventType.RoomMember.length + 1);
    const here = event.content?.membership === "join" || event.content?.membership === "invite";
    if (key.startsWith(`${EventType.RoomMember}\u0000`) && here && userId !== me && userId !== across?.botId) others.push(userId);
  }
  const named: string | undefined =
    one.state.get("m.room.name\u0000")?.content?.name || one.state.get("m.room.canonical_alias\u0000")?.content?.alias;
  const heroes: string[] = (one.raw.summary?.["m.heroes"] ?? []).filter((id: string) => id !== me && id !== across?.botId);
  const direct =
    others.length === 1 &&
    (across ? across.roomType === "dm" || across.roomType === null || saysDirect(across, others[0], beeperAccount(client)) : !named);
  const people = heroes.length ? heroes : others;
  const name = direct
    ? across
      ? member(others[0])
      : (named ?? member(others[0]))
    : (named ?? (people.length ? people.map(member).join(", ") : roomId));
  one.named = { contacts, me, name, direct, plain: plain(name) };
  return one.named;
}

export interface Found {
  id: string;
  name: string;
  archived: boolean;
  at: number;
}

/** Made chats' names as a search compares them, remembered by the name itself. */
const plainNames = new Map<string, string>();
const plainName = (name: string): string => {
  let found = plainNames.get(name);
  if (found === undefined) {
    if (plainNames.size > 500) plainNames.clear();
    plainNames.set(name, (found = plain(name)));
  }
  return found;
};

/** Every chat of the inbox and the archive whose name has this in it, whether it has been made or not. */
export function search(client: MatrixClient, text: string): Found[] {
  const wanted = plain(text.trim());
  if (!wanted) return [];
  const found: Found[] = [];
  const place = placer(client);
  for (const room of client.getRooms()) {
    const entry = place(room);
    if (!entry) continue;
    const name = nameOf(client, room);
    if (plainName(name).includes(wanted)) found.push({ id: room.roomId, name, archived: entry.archived, at: entry.at });
  }
  for (const one of places(beeperAccount(client), accountData(client), (id) => cold.has(id) || !!client.getRoom(id))) {
    const { name, plain: compared } = savedName(client, one.id, cold.get(one.id)!);
    if (compared.includes(wanted)) found.push({ id: one.id, name, archived: one.archived, at: one.at });
  }
  return found.sort((a, b) => b.at - a.at);
}

/** What push needs to know of the chats that haven't been made: their names, and what mutes them. */
export function coldRooms(client: MatrixClient) {
  return [...cold].map(([roomId, one]) => {
    const { name, direct } = savedName(client, roomId, one);
    return { roomId, tags: one.tags, mute: one.mute, name, direct };
  });
}
