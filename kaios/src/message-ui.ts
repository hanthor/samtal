// The screens of what can be done with a message: a numbered list, the reaction picker, deleting, forwarding and
// details. Every choice has a number key.

import { EventStatus, type MatrixClient, type MatrixEvent, type Room } from "matrix-js-sdk";

import {
  actionsOf,
  cannotForward,
  featuresOf,
  forwardContent,
  onServer,
  plainText,
  reactionsOf,
  toggleReaction,
} from "./actions.ts";
import { deliveries, encrypted, nameOf, personName, textOf, writerOf } from "./chats.ts";
import { grow, listing } from "./window.ts";
import { linksOf, openLink } from "./links.ts";
import { contactAddress } from "./rules/contacts.ts";
import { reactionChoices } from "./rules/features.ts";
import { el, type Screen, show } from "./ui";

const PAGE = 9;
const COLUMNS = 3;
const CHATS = 40;

export interface Context {
  client: MatrixClient;
  room: Room;
  eventId: string;
  /** Back to the chat, on this message, saying `said`. */
  back: (said?: string) => void;
  /** Says how something went that took a while, if the chat is still on the screen. */
  note: (said: string) => void;
  reply: () => void;
  edit: () => void;
}

const reason = (error: unknown) => (error instanceof Error ? error.message : String(error));
const focused = () => document.activeElement as HTMLElement;
const select = { label: "Select", run: () => focused().click() };

/** Runs the row that has the number `key`. */
const numbered = (key: string) => {
  const row = /^[1-9]$/.test(key) ? document.querySelectorAll<HTMLElement>("#screen .row")[Number(key) - 1] : undefined;
  row?.click();
  return !!row;
};

export function list(title: string, back: () => void, rows: [string, () => void][], above: HTMLElement[] = []): void {
  show({
    title,
    back,
    left: { label: "Back", run: back },
    ok: select,
    key: numbered,
    render: (root) =>
      root.append(
        ...above,
        ...rows.map(([label, run], i) => el("button", { className: "row", onclick: run }, el("b", {}, `${i + 1}  ${label}`))),
      ),
  });
}

const quote = (room: Room, event: MatrixEvent) => {
  const { name, text } = writerOf(room, event);
  return el("p", { className: "note about" }, `${name}: ${text}`);
};

export function openActions(context: Context): void {
  const { client, room, eventId, back } = context;
  const event = room.findEventById(eventId);
  if (!event) return back();
  const allowed = actionsOf(client, room, event);
  const here = () => openActions(context);
  const rows: [string, () => void][] = [];
  const offer = (when: boolean, label: string, run: () => void) => when && rows.push([label, run]);
  offer(event.status === EventStatus.NOT_SENT, "Send again", () => {
    client.resendEvent(event, room).catch(() => {});
    back();
  });
  offer(allowed.react, "React", () => openReactions(context, here));
  offer(allowed.reply, "Reply", context.reply);
  offer(allowed.edit && onServer(event), "Edit", context.edit);
  offer(allowed.copy, "Copy text", () => void copy(plainText(room, event)).then(back));
  const content = event.getContent();
  const readable = !event.isRedacted() && !event.isDecryptionFailure();
  const links = readable
    ? linksOf(plainText(room, event), content.format === "org.matrix.custom.html" ? String(content.formatted_body ?? "") : "")
    : [];
  offer(links.length === 1, "Open link", () => confirmLink(links[0], here, back));
  offer(links.length > 1, "Open a link", () => chooseLink(links, here, back));
  offer(allowed.forward, "Forward", () => forward(context, here));
  offer(allowed.delete, "Delete", () => confirmDelete(context, event, here));
  offer(true, "Details", () => details(context, event, here));
  list("Message", () => back(), rows, [quote(room, event)]);
}

function chooseLink(links: string[], back: () => void, done: () => void): void {
  const here = () => chooseLink(links, back, done);
  list("Links", back, links.map((url) => [url.replace(/^https?:\/\//, ""), () => confirmLink(url, here, done)]));
}

/** The whole address, and whose it is, before anything is opened: the words of a link can say something else. */
function confirmLink(url: string, back: () => void, done: () => void): void {
  show({
    title: "Open link?",
    back,
    left: { label: "Back", run: back },
    ok: {
      label: "Open",
      run: () => {
        openLink(url);
        done();
      },
    },
    render: (root) =>
      root.append(
        el("div", { className: "msg address", tabIndex: 0 }, el("p", { className: "note" }, `Site: ${new URL(url).host}`), el("p", { className: "note" }, url)),
      ),
  });
}

async function copy(text: string): Promise<string> {
  try {
    await navigator.clipboard.writeText(text);
    return "Copied";
  } catch {
    // An older way, where the clipboard is kept from pages.
    const area = el("textarea", { value: text });
    document.body.append(area);
    area.select();
    const done = document.execCommand("copy");
    area.remove();
    return done ? "Copied" : "This phone didn't let the text be copied.";
  }
}

/** A grid of nine, one for each number key; what is on the message already comes first, to add to or take back. */
function openReactions(context: Context, back: () => void, page = 0): void {
  const { client, room, eventId } = context;
  const features = featuresOf(room);
  const on = reactionsOf(client, room, eventId);
  const mine = new Set(on.filter((one) => one.mine).map((one) => one.key));
  const there = on.flatMap((one) => (one.mine ? one.key : features ? (features.reactionKey(one.key) ?? []) : one.key));
  const choices = [...new Set([...there, ...reactionChoices(features?.allowedReactions ?? null)])];
  const pages = Math.ceil(choices.length / PAGE);
  const choose = (key: string) => {
    context.back();
    toggleReaction(client, room, eventId, key).catch((error) => context.note(`Reaction not sent: ${reason(error)}`));
  };
  const next = () => openReactions(context, back, (page + 1) % pages);
  const cells = () => [...document.querySelectorAll<HTMLElement>("#screen .cell")];
  const screen: Screen = {
    title: pages > 1 ? `React ${page + 1}/${pages}` : "React",
    back,
    left: { label: "Back", run: back },
    ok: { label: "Select", run: () => focused().click() },
    right: pages > 1 ? { label: "More", run: next } : undefined,
    key: (key) => {
      if (key === "0" && pages > 1) return next(), true;
      const all = cells();
      if (/^[1-9]$/.test(key)) return all[Number(key) - 1]?.click(), true;
      const step = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -COLUMNS, ArrowDown: COLUMNS }[key];
      if (!step) return false;
      all[all.indexOf(focused()) + step]?.focus();
      return true;
    },
    render: (root) =>
      root.append(
        el(
          "div",
          { className: "grid" },
          ...choices.slice(page * PAGE, (page + 1) * PAGE).map((key, i) => {
            const cell = el("button", { className: mine.has(key) ? "cell on" : "cell", onclick: () => choose(key) }, key, el("small", {}, String(i + 1)));
            cell.setAttribute("aria-label", mine.has(key) ? `Take back ${key}` : key);
            return cell;
          }),
        ),
        el("p", { className: "note" }, `1–9 choose${pages > 1 ? ", 0 more" : ""}. Choosing your own takes it back.`),
      ),
  };
  show(screen);
}

function confirmDelete(context: Context, event: MatrixEvent, back: () => void): void {
  const { client, room } = context;
  const sent = onServer(event);
  const remove = () => {
    if (!sent) {
      client.cancelPendingEvent(event);
      return context.back();
    }
    context.back();
    client.redactEvent(room.roomId, event.getId()!).catch((error) => context.note(`Not deleted: ${reason(error)}`));
  };
  list(
    "Delete message?",
    back,
    [
      ["Keep it", back],
      [sent ? "Delete for everyone" : "Delete", remove],
    ],
    [quote(room, event)],
  );
}

function forward(context: Context, back: () => void, limit = CHATS): void {
  const { client, room, eventId } = context;
  const event = room.findEventById(eventId);
  if (!event) return back();
  const { entries: rooms, more } = listing(client, false);
  const send = (target: Room) => {
    const name = nameOf(client, target);
    const why = cannotForward(room, event, target);
    const again = () => forward(context, back, limit);
    if (why) return list("Can't forward", again, [["Choose another chat", again]], [el("p", { className: "note error" }, why)]);
    const go = () => {
      const { type, content } = forwardContent(room, event);
      context.back(`Forwarding to ${name}…`);
      client
        .sendEvent(target.roomId, type as any, content as any)
        .then(() => context.note(`Forwarded to ${name}`))
        .catch((error) => context.note(`Not forwarded: ${reason(error)}`));
    };
    // E2E-2: what was private doesn't leave encryption without a word.
    if (encrypted(room) && !encrypted(target)) {
      return list("Not encrypted", again, [["Choose another chat", again], ["Forward anyway", go]], [
        el("p", { className: "note" }, `${name} isn't encrypted. This message came from an encrypted chat.`),
      ]);
    }
    go();
  };
  show({
    title: "Forward to",
    back,
    left: { label: "Back", run: back },
    ok: { label: "Send", run: () => focused().click() },
    render: (root) => {
      root.append(
        ...rooms.slice(0, limit).map(({ room: target }) =>
          el("button", { className: "row", onclick: () => send(target) }, el("b", {}, nameOf(client, target))),
        ),
      );
      if (rooms.length > limit || more) {
        const longer = async () => {
          if (rooms.length <= limit) await grow(client, false);
          forward(context, back, limit + CHATS);
        };
        root.append(el("button", { className: "row", onclick: () => void longer() }, el("b", {}, "More chats…")));
      }
    },
  });
}

function details(context: Context, event: MatrixEvent, back: () => void): void {
  const { client, room } = context;
  const sender = event.getSender()!;
  const mine = sender === client.getUserId();
  const when = (millis: number) => new Date(millis).toLocaleString([], { dateStyle: "medium", timeStyle: "short" });
  const address = contactAddress(sender);
  const report = mine ? deliveries(room)[event.getId()!] : undefined;
  const readers = room
    .getReceiptsForEvent(event)
    .map((receipt) => receipt.userId)
    .filter((userId) => userId !== client.getUserId());
  const lines = [
    `From: ${mine ? "You" : writerOf(room, event).name}${address ? ` (${address})` : ""}`,
    `${mine ? "Sent" : "Received"}: ${when(event.getTs())}`,
    event.status === EventStatus.NOT_SENT ? "Not sent" : !onServer(event) ? "Sending" : report ? `Network: ${report === "Failed" ? "not delivered" : report.toLowerCase()}` : "",
    event.replacingEvent() && !event.isRedacted() ? `Edited: ${when(event.replacingEvent()!.getTs())}` : "",
    encrypted(room) ? "End-to-end encrypted" : "Not encrypted",
    ...reactionsOf(client, room, event.getId()!).map(
      (one) => `${one.key} ${one.senders.map((userId) => (userId === client.getUserId() ? "You" : personName(room, userId))).join(", ")}`,
    ),
    readers.length ? `Read by: ${readers.map((userId) => personName(room, userId)).join(", ")}` : "",
    textOf(event, false),
  ].filter(Boolean);
  show({
    title: "Details",
    back,
    left: { label: "Back", run: back },
    render: (root) => root.append(el("div", { className: "msg", tabIndex: 0 }, ...lines.map((line) => el("p", { className: "note" }, line)))),
  });
}
