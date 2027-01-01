// What has arrived since the snapshot, asked for in one request while the SDK loads. It only reads: the token is one
// the SDK has been past, so the server keeps everything for the SDK, and nothing here answers for a message.
// Encrypted ones are shown as waiting until the encryption is ready. No SDK here.

import type { Session } from "./session.ts";
import { type Chat, cut, type Message, MESSAGES_KEPT, type Snapshot } from "./snapshot.ts";

export interface Raw {
  type: string;
  event_id: string;
  room_id: string;
  sender: string;
  origin_server_ts: number;
  content: Record<string, any>;
}

const TYPES = ["m.room.message", "m.room.encrypted", "m.sticker"];
const DELETION = "m.room.redaction";
const NOTHING = { not_types: ["*"] };
const FILTER = JSON.stringify({
  presence: NOTHING,
  account_data: NOTHING,
  room: { ephemeral: NOTHING, account_data: NOTHING, state: { types: [], lazy_load_members: true }, timeline: { limit: 5, types: [...TYPES, DELETION] } },
});

/** What a message reads as, from its content alone. */
export function readable(type: string, content: Record<string, any>): string {
  if (type === "m.sticker") return "🖼 Sticker";
  const { msgtype, body } = content;
  if (msgtype === "m.image") return "📷 Photo";
  if (msgtype === "m.video") return "🎬 Video";
  if (msgtype === "m.audio") return "🎤 Audio";
  if (msgtype === "m.file") return "📎 File";
  return typeof body === "string" ? cut(body.replace(/^(> .*\n)+\n/, "")) : "";
}

const shown = (raw: Raw) =>
  TYPES.includes(raw.type) && !["m.replace", "m.annotation"].includes(raw.content?.["m.relates_to"]?.rel_type) && Object.keys(raw.content ?? {}).length > 0;

function message(session: Session, chat: Chat, raw: Raw): Message {
  const waiting = raw.type === "m.room.encrypted";
  const mine = raw.sender === session.userId;
  const known = chat.messages?.find((one) => one.sender === raw.sender)?.who;
  return {
    id: raw.event_id,
    ts: raw.origin_server_ts,
    mine,
    sender: raw.sender,
    who: mine ? "" : (known ?? ""),
    text: waiting ? "New message, opening…" : readable(raw.type, raw.content),
    ...(waiting && { waiting }),
  };
}

/** The line under a chat's title. */
const line = (chat: Chat, text: string) => [chat.network, text].filter(Boolean).join(" · ");

/** Pinned chats stay first; what has something new comes before the rest, newest first. */
export function place(chats: Chat[], fresh: Map<string, number>): Chat[] {
  const rank = (chat: Chat) => (chat.pinned ? 2 : fresh.has(chat.id) ? 1 : 0);
  return [...chats].sort((a, b) => rank(b) - rank(a) || (fresh.get(b.id) ?? 0) - (fresh.get(a.id) ?? 0));
}

/** Puts one message into its chat, in place of the same one where it is there. */
export function take(chat: Chat, one: Message): void {
  const messages = (chat.messages ??= []);
  const at = messages.findIndex((other) => other.id === one.id);
  if (at < 0) messages.push(one);
  else if (!one.waiting) messages[at] = one;
  messages.splice(0, messages.length - MESSAGES_KEPT);
  if (messages.at(-1)?.id === one.id) {
    chat.about = line(chat, one.text);
    chat.ts = one.ts;
  }
}

/** Adds to the snapshot what is new. The answer holds the encrypted events, newest last. */
export async function peek(session: Session, snapshot: Snapshot, changed: () => void): Promise<Raw[]> {
  if (!snapshot.since) return [];
  // Synapse answers a repeated request from its cache for a while, without what has arrived since. The token stays the
  // same until the snapshot is written again, so a few milliseconds' wait, never the same, tells the requests apart.
  const timeout = String(1 + Math.floor(Math.random() * 999));
  const query = new URLSearchParams({ since: snapshot.since, timeout, set_presence: "offline", filter: FILTER });
  const response = await fetch(`${session.baseUrl}/_matrix/client/v3/sync?${query}`, {
    headers: { Authorization: `Bearer ${session.accessToken}` },
    signal: AbortSignal.timeout(20_000),
  });
  if (!response.ok) return [];
  const joined: Record<string, { timeline?: { events?: Raw[]; limited?: boolean } }> = (await response.json()).rooms?.join ?? {};
  const byId = new Map(snapshot.chats.map((chat) => [chat.id, chat]));
  const fresh = new Map<string, number>();
  const sealed: Raw[] = [];
  for (const [roomId, { timeline }] of Object.entries(joined)) {
    const chat = byId.get(roomId);
    const all = timeline?.events ?? [];
    const events = all.filter(shown);
    if (!chat) continue;
    const gone = new Set(all.filter((one) => one.type === DELETION).map((one) => one.content?.redacts ?? (one as { redacts?: string }).redacts));
    if (chat.messages?.some((one) => gone.has(one.id))) {
      // What was deleted meanwhile is not to be read here.
      chat.messages = chat.messages.filter((one) => !gone.has(one.id));
      chat.about = line(chat, chat.messages.at(-1)?.text ?? "");
      changed();
    }
    // With a gap, what was kept doesn't join on to what is new.
    if (timeline?.limited) chat.messages = [];
    if (!events.length) continue;
    for (const event of events) {
      const raw = { ...event, room_id: roomId };
      take(chat, message(session, chat, raw));
      if (raw.type === "m.room.encrypted") sealed.push(raw);
    }
    const last = events.at(-1)!;
    fresh.set(roomId, last.origin_server_ts);
    if (last.sender !== session.userId) chat.unread = (chat.unread ?? 0) + events.filter((one) => one.sender !== session.userId).length;
  }
  if (!fresh.size) return [];
  snapshot.chats = place(snapshot.chats, fresh);
  changed();
  return sealed.sort((a, b) => a.origin_server_ts - b.origin_server_ts);
}
