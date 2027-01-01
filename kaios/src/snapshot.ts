// The recent chats as they were last shown, with their newest messages, so that they can be read and answered
// while the account loads. It holds decrypted text and contact names, and is only ever stored sealed (vault.ts).
// No SDK here: the first screen loads this.

import { get, put } from "./vault.ts";

/** How many chats have a row, how many of those are drawn, and how many keep messages. */
export const ROWS_KEPT = 200;
export const CHATS_KEPT = 20;
export const MESSAGES_KEPT = 20;
const LONGEST = 2000;

export interface Message {
  id: string;
  ts: number;
  mine: boolean;
  sender: string;
  who: string;
  text: string;
  quote?: string;
  /** Arrived encrypted and isn't decrypted yet. */
  waiting?: boolean;
}

export interface Chat {
  id: string;
  title: string;
  /** The line under the title. */
  about: string;
  /** When its last message was. */
  ts?: number;
  network?: string;
  unread?: number;
  pinned?: boolean;
  encrypted: boolean;
  messages?: Message[];
}

export interface Snapshot {
  userId: string;
  /** The sync token of what this shows. */
  since?: string;
  chats: Chat[];
}

const NAME = "snapshot";
const OLD_KEY = "samtal.list";

export const cut = (text: string) => (text.length > LONGEST ? `${text.slice(0, LONGEST)}…` : text);

export async function loadSnapshot(userId: string): Promise<Snapshot | undefined> {
  // An earlier version kept the list, contact names included, in the clear.
  localStorage.removeItem(OLD_KEY);
  const kept = await get<Snapshot>(NAME);
  return kept?.userId === userId && Array.isArray(kept.chats) ? kept : undefined;
}

export function saveSnapshot(snapshot: Snapshot): Promise<void> {
  return put(NAME, snapshot);
}

/**
 * A chat's messages: what is here now, with older ones from before where the two overlap, since a launch brings
 * only a few of each chat. `gone` are messages that have been deleted since, which must not come back.
 */
export function merge(before: Message[] = [], now: Message[], gone: ReadonlySet<string> = new Set()): Message[] {
  const here = new Set(now.map((one) => one.id));
  const joins = before.findIndex((one) => here.has(one.id));
  const earlier = joins < 0 ? [] : before.slice(0, joins).filter((one) => !gone.has(one.id) && !here.has(one.id));
  const known = new Map(before.map((one) => [one.id, one]));
  // What can't be read yet keeps what was read of it last time.
  const read = now.map((one) => (one.waiting && known.get(one.id)?.waiting === undefined ? (known.get(one.id) ?? one) : one));
  return [...earlier, ...read].slice(-MESSAGES_KEPT);
}
