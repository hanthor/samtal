// The one outbox of the app, and how a message in it is drawn. No SDK here.

import { Drafts, type Kept } from "./drafts.ts";
import { Outbox, type Queued } from "./outbox.ts";
import type { Message } from "./snapshot.ts";
import { el } from "./ui.ts";
import { get, getBytes, names, put, putBytes, remove } from "./vault.ts";

let box: Outbox | undefined;

const BLOB = "blob:";

export function outbox(userId: string): Outbox {
  return (box ??= new Outbox({
    load: async () => {
      const kept = await get<{ userId: string; all: Queued[] }>("outbox");
      return kept?.userId === userId ? kept.all : undefined;
    },
    save: (all) => put("outbox", { userId, all }),
    blobs: {
      put: (id, bytes) => putBytes(BLOB + id, bytes),
      get: (id) => getBytes(BLOB + id),
      delete: (id) => remove(BLOB + id),
      ids: async () => (await names()).filter((name) => name.startsWith(BLOB)).map((name) => name.slice(BLOB.length)),
    },
  }));
}

export function forgetOutbox(): void {
  box = undefined;
}

/** A message as it was saved: to be read, with nothing to do to it. */
export function savedBubble(one: Message): HTMLElement {
  const node = el("div", { className: one.mine ? "msg mine" : "msg", tabIndex: -1 }, one.text);
  if (one.quote) node.prepend(el("span", { className: "quote" }, one.quote));
  const time = new Date(one.ts).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
  node.append(el("small", {}, `${one.who ? `${one.who} · ` : ""}${time}`));
  node.dataset.id = one.id;
  return node;
}

export function queuedState(queue: Outbox, one: Queued): string {
  if (one.failed) return `not sent: ${one.failed}`;
  const percent = queue.progress(one.txnId);
  if (percent !== undefined) return `sending ${percent}%`;
  return queue.isSending(one.txnId) ? "sending" : "waiting to send";
}

export function queuedBubble(queue: Outbox, one: Queued): HTMLElement {
  const node = el("div", { className: "msg mine queued", tabIndex: -1 }, one.text);
  node.append(el("small", {}, queuedState(queue, one)));
  node.dataset.id = `queued:${one.txnId}`;
  return node;
}

/** The queued message that has the focus. */
export function focusedQueued(queue: Outbox): Queued | undefined {
  const id = (document.activeElement as HTMLElement | null)?.dataset.id;
  return id?.startsWith("queued:") ? queue.items().find((one) => `queued:${one.txnId}` === id) : undefined;
}

type Keys = { left?: { label: string; run: () => void }; ok?: { label: string; run: () => void } };

/** The soft keys of a queued message: cancel what waits; send again or delete what failed. */
export function queuedKeys(queue: Outbox, one: Queued, flush: () => void): Keys {
  if (queue.isSending(one.txnId)) return {};
  const cancel = () => void queue.cancel(one.txnId);
  if (!one.failed) {
    const label = one.dispatched ? "Stop trying" : "Cancel send";
    return { left: { label, run: cancel }, ok: { label, run: cancel } };
  }
  return { left: { label: "Delete", run: cancel }, ok: { label: "Send again", run: () => (queue.retry(one.txnId), flush()) } };
}

export const drafts = new Drafts();

/** Reads the account's drafts, and keeps them from now on. */
export function openDrafts(userId: string): Promise<void> {
  addEventListener("pagehide", () => void drafts.flush());
  document.addEventListener("visibilitychange", () => document.hidden && void drafts.flush());
  return drafts.open({
    load: async () => {
      const kept = await get<{ userId: string; all: Kept }>("drafts");
      return kept?.userId === userId ? kept.all : undefined;
    },
    save: (all) => put("drafts", { userId, all }),
  });
}

/** When, as a chat's row has it: the time today, the day this week, else the date. */
export function when(ts: number | undefined, now = Date.now()): string {
  if (!ts) return "";
  const then = new Date(ts);
  if (then.toDateString() === new Date(now).toDateString()) return then.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
  if (now - ts < 6 * 24 * 60 * 60 * 1000 && ts <= now) return then.toLocaleDateString([], { weekday: "short" });
  return then.toLocaleDateString([], { month: "short", day: "numeric" });
}
