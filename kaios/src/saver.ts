// Writes the snapshot from what the SDK has: a little after something changes, at once when the app is put away,
// and soon after a deletion.

import { MatrixEventEvent, type MatrixClient, type MatrixEvent, type Room, RoomEvent } from "matrix-js-sdk";

import { breathe } from "./breathe.ts";
import { botOf, bridgeOf, encrypted, isBridged, nameOf, textOf, writerOf } from "./chats.ts";
import { listing, unmade } from "./window.ts";
import { isMessage, lastMessage } from "./recency.ts";
import { type Chat, CHATS_KEPT, cut, loadSnapshot, merge, type Message, MESSAGES_KEPT, ROWS_KEPT, saveSnapshot } from "./snapshot.ts";

/** A launch has enough to do: what was just written is to be sent, and what arrived shown, before this starts. */
const SETTLE_MILLIS = 20_000;
/** Chats that are given a screenful after a launch, which brings only a few messages of each. */
const FILLED = 8;

function messageOf(
  client: MatrixClient,
  room: Room,
  event: MatrixEvent,
  botId: string | null,
  names: Map<string, string>,
): Message {
  const mine = event.getSender() === client.getUserId();
  const writer = writerOf(room, event, botId, names);
  const original = event.replyEventId && !event.isRedacted() ? room.findEventById(event.replyEventId) : undefined;
  const said = original ? writerOf(room, original, botId, names) : undefined;
  return {
    id: event.getId()!,
    ts: event.getTs(),
    mine,
    sender: event.getSender()!,
    who: mine ? "" : writer.name,
    text: cut(writer.text),
    ...(said && { quote: cut(`${said.name}: ${said.text}`) }),
    ...(event.getType() === "m.room.encrypted" || event.isDecryptionFailure() ? { waiting: true } : {}),
  };
}

async function build(client: MatrixClient): Promise<void> {
  const userId = client.getUserId()!;
  const before = await loadSnapshot(userId);
  const old = new Map(before?.chats.map((chat) => [chat.id, chat]));
  // The token of what has been dealt with: the store's moves on before its events have been.
  const since = client.getSyncStateData()?.nextSyncToken;
  const chats: Chat[] = [];
  for (const [index, { room, pinned }] of listing(client, false).entries.slice(0, ROWS_KEPT).entries()) {
    await breathe();
    const network = bridgeOf(room)?.name;
    const chat: Chat = {
      id: room.roomId,
      title: nameOf(client, room),
      about: "",
      encrypted: encrypted(room),
      ...(network && { network }),
      ...(pinned && { pinned }),
    };
    const unread = room.getUnreadNotificationCount();
    if (unread) chat.unread = unread;
    let last = lastMessage(room);
    if (index < CHATS_KEPT) {
      const timeline = room.getLiveTimeline().getEvents();
      const events = timeline.filter((event) => isMessage(event) && !event.status).slice(-MESSAGES_KEPT);
      for (const event of events) {
        if (event.shouldAttemptDecryption()) await client.decryptEventIfNeeded(event);
        await breathe();
      }
      const gone = new Set(timeline.filter((event) => event.getType() === "m.room.redaction").map((event) => String(event.getContent().redacts ?? event.event.redacts)));
      const names = new Map<string, string>();
      const botId = botOf(room);
      const now = events.map((event) => messageOf(client, room, event, botId, names));
      chat.messages = merge(old.get(room.roomId)?.messages, now, gone);
      last = events.at(-1) ?? last;
    } else if (last?.shouldAttemptDecryption()) last = undefined;
    const text = last ? textOf(last, isBridged(last, botOf(room))) : "";
    const ts = last?.getTs() ?? old.get(room.roomId)?.ts;
    if (ts) chat.ts = ts;
    const kept = old.get(room.roomId)?.about;
    chat.about = (!last || last.getType() === "m.room.encrypted") && kept ? kept : [network, cut(text)].filter(Boolean).join(" · ");
    chats.push(chat);
  }
  // Rows from before, of chats this launch hasn't made: something new in one of them still shows on the first screen.
  const rest = unmade(client);
  chats.push(...(before?.chats ?? []).filter((chat) => rest.has(chat.id)).slice(0, ROWS_KEPT - chats.length));
  await saveSnapshot({ userId, since: since ?? before?.since, chats });
}

export function keepSnapshot(client: MatrixClient): void {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let due = Infinity;
  let running = false;
  let dirty = false;
  let cost = 0;
  let last = 0;

  const run = async () => {
    due = Infinity;
    if (running) {
      dirty = true;
      return;
    }
    running = true;
    const began = performance.now();
    await build(client).catch(() => {});
    cost = performance.now() - began;
    last = performance.now();
    running = false;
    if (dirty) {
      dirty = false;
      soon();
    }
  };
  const at = (wait: number) => {
    const when = performance.now() + wait;
    if (when >= due) return;
    clearTimeout(timer);
    due = when;
    timer = setTimeout(() => void run(), wait);
  };
  const settled = performance.now() + SETTLE_MILLIS;
  // A busy account changes all the time: not more often than it is worth.
  const soon = () => at(Math.max(1500, settled - performance.now(), last + Math.max(10_000, cost * 20) - performance.now()));

  client.on(RoomEvent.Timeline, soon);
  client.on(RoomEvent.Name, soon);
  client.on(RoomEvent.Receipt, soon);
  client.on(RoomEvent.Tags, soon);
  client.on(RoomEvent.MyMembership, soon);
  client.on(MatrixEventEvent.Decrypted, soon);
  // What is deleted must not stay readable here.
  client.on(RoomEvent.Redaction, () => at(200));
  document.addEventListener("visibilitychange", () => document.hidden && at(0));

  soon();
  // Then, a chat at a time, the newest chats get a screenful, for the next launch.
  setTimeout(async () => {
    for (const { room } of listing(client, false).entries.slice(0, FILLED)) {
      const here = room.getLiveTimeline().getEvents().filter(isMessage).length;
      if (here < 8 && room.getLiveTimeline().getPaginationToken("b" as any)) await client.scrollback(room, 20).catch(() => {});
      await breathe();
    }
    soon();
  }, SETTLE_MILLIS);
}
