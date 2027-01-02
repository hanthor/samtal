// The first screen: the recent chats as they were saved, to read and to answer, before matrix-js-sdk and the
// encryption have loaded. Nothing imported here may pull them in (e2e/perf.mjs checks the size of what it loads).

import "./boot-sw";
import "./style.css";
import type { Queued } from "./outbox.ts";
import { peek, place, type Raw, readable, take } from "./peek.ts";
import { drafts, focusedQueued, openDrafts, outbox, queuedBubble, queuedKeys, savedBubble, when } from "./queue.ts";
import { savedSession, type Session } from "./session.ts";
import { type Chat, loadSnapshot, type Message, type Snapshot } from "./snapshot.ts";
import { el, labels, redraw, type Screen, show } from "./ui.ts";
import { wipe, unwipe } from "./vault.ts";

const ROWS = 40;

/** What the app is given when it takes over from the first screen. */
export interface First {
  /** Ends the first screen; says where the person was. */
  leave: () => { room?: string; focus?: string; selection?: [number, number] };
  /** The messages saved of a chat. */
  saved: (roomId: string) => Message[];
  /** Called as soon as the encryption can be used, long before the account has loaded. */
  decrypt: (open: (raw: Raw) => Promise<{ type: string; content: Record<string, any> } | undefined>) => void;
}

const painted = () =>
  new Promise<void>((resolve) => {
    // A hidden window draws no frames.
    requestAnimationFrame(() => setTimeout(resolve));
    setTimeout(resolve, 200);
  });

async function loading(session: Session): Promise<void> {
  const queue = outbox(session.userId);
  let snapshot: Snapshot | undefined;
  let at: string | undefined;
  let focus: string | undefined;
  let left = false;
  let current: Screen;

  const draw = () => !left && redraw(current);

  function list(chosen?: string): void {
    at = undefined;
    current = {
      title: "Chats · updating",
      ok: { label: "Open", run: () => (document.activeElement as HTMLElement).click() },
      render: (root) => {
        const chats = snapshot?.chats ?? [];
        if (!chats.length) root.append(el("p", { className: "note" }, "Loading your chats… The first time takes longest."));
        for (const one of chats.slice(0, ROWS)) {
          const marks = [one.pinned && "📌", !one.encrypted && "🔓"].filter(Boolean).join("");
          const count = one.unread ?? 0;
          const waiting = queue.items(one.id);
          const draft = drafts.of(one.id);
          const about = waiting.length
            ? `✎ ${waiting.length} ${waiting.some((q) => q.failed) ? "not sent" : "waiting to send"}`
            : draft
              ? `Draft: ${draft.text}`
              : one.about;
          const row = el(
            "button",
            { className: count ? "row unread" : "row", onclick: () => chat(one.id) },
            el("time", {}, when(draft?.at ?? one.ts)),
            el("b", {}, `${marks ? `${marks} ` : ""}${one.title}${count ? ` (${count})` : ""}`),
            el("span", {}, about || " "),
          );
          row.dataset.id = one.id;
          root.append(row);
        }
      },
    };
    show(current);
    if (chosen) document.querySelector<HTMLElement>(`[data-id="${CSS.escape(chosen)}"]`)?.focus();
  }

  function chat(roomId: string): void {
    const found = (): Chat | undefined => snapshot?.chats.find((one) => one.id === roomId);
    at = focus = roomId;
    const input = el("input", { type: "text", placeholder: "Message", value: drafts.get(roomId) ?? "" });
    input.setAttribute("aria-label", "Message");
    input.oninput = () => drafts.set(roomId, input.value);
    const box = el("div", { className: "chat" });
    const back = () => list(roomId);
    const send = () => {
      const text = input.value.trim();
      if (!text) return;
      input.value = "";
      drafts.delete(roomId);
      void queue.add({ roomId, text, early: true, encrypted: found()?.encrypted });
      box.scrollTop = box.scrollHeight;
    };
    const queued = () => focusedQueued(queue);
    current = {
      title: found()?.title ?? "Chat",
      back,
      get left() {
        const one = queued();
        return one ? queuedKeys(queue, one, () => {}).left : undefined;
      },
      get ok() {
        const one = queued();
        if (one) return queuedKeys(queue, one, () => {}).ok;
        return document.activeElement === input ? { label: "Send", run: send } : undefined;
      },
      right: { label: "Chats", run: back },
      render: (root) => {
        const atEnd = box.scrollHeight - box.scrollTop - box.clientHeight < 40;
        const focused = (document.activeElement as HTMLElement | null)?.dataset.id;
        const scrolled = box.scrollTop;
        const typing = document.activeElement === input;
        const saved = found()?.messages ?? [];
        box.replaceChildren(
          ...(saved.length ? [] : [el("p", { className: "note" }, "Messages show when the chat has loaded.")]),
          ...saved.map(savedBubble),
          ...queue.items(roomId).map((one: Queued) => queuedBubble(queue, one)),
        );
        root.append(box, el("p", { className: "note" }, "Updating…"), el("div", { className: "composer" }, input));
        // Redrawing takes the focus from what it moves.
        if (typing) input.focus();
        queueMicrotask(() => {
          if (focused) box.querySelector<HTMLElement>(`[data-id="${CSS.escape(focused)}"]`)?.focus({ preventScroll: true });
          box.scrollTop = focused || !atEnd ? scrolled : box.scrollHeight;
          labels();
        });
      },
    };
    show(current);
    input.focus();
    box.scrollTop = box.scrollHeight;
  }

  const wanted = /^#room=(.+)$/.exec(location.hash)?.[1];
  if (wanted) history.replaceState(null, "", location.pathname);
  list();
  const stop = queue.onChange(draw);
  const opened = (event: MessageEvent) => !left && typeof event.data?.open === "string" && chat(event.data.open);
  navigator.serviceWorker?.addEventListener("message", opened);

  // A vault that doesn't answer must not keep the app from loading.
  await Promise.race([
    Promise.all([loadSnapshot(session.userId).then((kept) => (snapshot = kept)), openDrafts(session.userId)]),
    new Promise((resolve) => setTimeout(resolve, 3000)),
  ]);
  // Whoever has already chosen something keeps it, and gets its draft where nothing is typed yet.
  if (at) {
    const input = document.querySelector<HTMLInputElement>(".composer input");
    if (input && !input.value) input.value = drafts.get(at) ?? "";
  } else {
    if (wanted) chat(decodeURIComponent(wanted));
    else list();
  }
  const sealed: Promise<Raw[]> = snapshot ? peek(session, snapshot, draw).catch(() => []) : Promise.resolve([]);

  const first: First = {
    leave: () => {
      left = true;
      stop();
      navigator.serviceWorker?.removeEventListener("message", opened);
      const active = document.activeElement as HTMLElement | null;
      const selection: [number, number] | undefined =
        active instanceof HTMLInputElement ? [active.selectionStart ?? 0, active.selectionEnd ?? 0] : undefined;
      return { room: at, focus: at ?? active?.dataset.id ?? focus, selection };
    },
    saved: (roomId) => snapshot?.chats.find((one) => one.id === roomId)?.messages ?? [],
    decrypt: async (open) => {
      // The newest first: they are what is being waited for. Each one redraws the whole screen,
      // and 60 of them back to back kept the keys waiting behind redraws nobody could read that
      // fast (modelled: 60 redraws become 3-10 at 2-15ms a decryption). The first shows at
      // once, then at most one redraw every 100ms, and one at the end with all of them: what is
      // read still fills in as fast as it can be read.
      let drawnAt = -Infinity;
      let waiting: ReturnType<typeof setTimeout> | undefined;
      const soon = () => {
        const wait = drawnAt + 100 - performance.now();
        if (wait <= 0) {
          drawnAt = performance.now();
          draw();
        } else if (!waiting) {
          waiting = setTimeout(() => {
            waiting = undefined;
            drawnAt = performance.now();
            draw();
          }, wait);
        }
      };
      for (const raw of (await sealed).reverse().slice(0, 60)) {
        const clear = await open(raw).catch(() => undefined);
        const chat = snapshot?.chats.find((one) => one.id === raw.room_id);
        const message = chat?.messages?.find((one) => one.id === raw.event_id);
        if (!clear || !chat || !message) continue;
        delete message.waiting;
        take(chat, { ...message, text: readable(clear.type, clear.content) });
        soon();
      }
      clearTimeout(waiting);
      if (snapshot) snapshot.chats = place(snapshot.chats, new Map());
      draw();
    },
  };

  await painted();
  const app = await import("./main.ts");
  await app.open(session, first);
}

const session = savedSession();
if (session) void loading(session);
else {
  // Nothing is kept of an account that isn't signed in.
  void wipe().then(async () => {
    unwipe();
    (await import("./main.ts")).welcome();
  });
}
