import "./boot-sw";
import {
  ClientEvent,
  Direction,
  type MatrixClient,
  type MatrixEvent,
  MatrixEventEvent,
  NotificationCountType,
  type Room,
  RoomEvent,
} from "matrix-js-sdk";

import "./style.css";
import { actionsOf, editContent, featuresOf, plainText, reactionsOf, textContent, toggleReaction } from "./actions.ts";
import { callMenu, inCall, placeCall, watchCalls } from "./call-ui.ts";
import { callable } from "./call-rules.ts";
import { bridgeOf, deliveries, encrypted, isBridged, nameOf, textOf, writerOf } from "./chats.ts";
import { watchContacts } from "./contacts.ts";
import { conversations, placer } from "./inbox.ts";
import { openActions } from "./message-ui.ts";
import { ask, isMessage, lastMessage } from "./recency.ts";
import { isVerified, login, logout, resolveServer, savedSession, type Session, start, takesPassword, unlock } from "./matrix";
import { answerCode, BEEPER_HOMESERVER, sendCode } from "./rules/beeper.ts";
import { effectiveServerInput, isBeeper, typedMxid } from "./rules/servers.ts";
import { fetchImage, type Media, mediaOf } from "./media.ts";
import { dismiss, dismissAll, notificationState, notify, toggleNotifications } from "./notify.ts";
import { checkPush, forgetPush, syncPush, testPush } from "./push.ts";
import { onPlayer, playerLine, playing, stop, toggle } from "./player.ts";
import { type Verification, verifyWithDevice } from "./verify.ts";
import { remember, remembered, type Row } from "./snapshot.ts";
import { el, isShowing, labels, redraw, retitle, type Screen, show } from "./ui";

/** How many rows are drawn at once: an account on Beeper can have thousands of chats. */
const ROWS = 40;

let client: MatrixClient;
let onChange: (() => void) | undefined;
/** What the message box of a chat is for, where it isn't a new message. */
const composing = new Map<string, { reply?: string; edit?: string; before?: string }>();
/** Quoted messages that aren't among a chat's kept ones, as far as they were fetched. */
const quoted = new Map<string, MatrixEvent | null>();
/** Puts a line above the message box of the chat on the screen. */
let noted: { roomId: string; say: (text: string) => void } | undefined;
/** The chat on the screen, which notifies nothing while the app is in front. */
let reading: string | undefined;

function message(title: string, text: string): void {
  show({ title, render: (root) => root.append(el("p", { className: "note" }, text)) });
}

const reason = (error: unknown) => (error instanceof Error ? error.message : String(error));

// Whether this phone can be pushed to (push.ts).

async function pushCheck(back: () => void, anew = false, said = ""): Promise<void> {
  onChange = reading = undefined;
  const signedIn = savedSession() ? client : undefined;
  // A call that came while waiting for an answer keeps the screen.
  const draw = (lines: string[], done: boolean) =>
    !inCall() &&
    show({
      title: "Push check",
      back,
      left: { label: "Back", run: back },
      ok: done ? { label: "Test push", run: () => void testPush().catch(reason).then((answer) => pushCheck(back, false, answer)) } : undefined,
      right: done ? { label: "Renew", run: () => void pushCheck(back, true) } : undefined,
      // One focusable block, so that Up and Down scroll through what doesn't fit.
      render: (root) =>
        root.append(el("div", { className: "msg", tabIndex: 0 }, ...lines.map((line) => el("p", { className: "note" }, line)))),
    });
  draw(["Checking…"], false);
  const lines = await checkPush(signedIn, anew);
  draw(said ? [said, ...lines] : lines, true);
}

// Sign in

function welcome(): void {
  onChange = reading = undefined;
  menu("Samtal", [
    ["Beeper", () => beeperEmail()],
    ["Matrix account", () => matrixForm()],
    ["Push check", () => void pushCheck(welcome)],
  ]);
}

function menu(title: string, items: [string, () => void][], back?: () => void): void {
  show({
    title,
    back,
    left: back && { label: "Back", run: back },
    ok: { label: "Select", run: () => (document.activeElement as HTMLElement).click() },
    render: (root) =>
      root.append(
        ...items.map(([label, run]) => el("button", { className: "row", onclick: run }, el("b", {}, label))),
      ),
  });
}

interface Field {
  label: string;
  type?: string;
  value?: string;
  optional?: boolean;
}

function form(
  title: string,
  fields: Field[],
  action: string,
  submit: (values: string[]) => Promise<void>,
  back: () => void,
  note = "",
): void {
  const inputs = fields.map(({ label, type = "text", value = "" }) => {
    const input = el("input", { type, value, autocomplete: "off" });
    input.setAttribute("autocapitalize", "off");
    input.setAttribute("aria-label", label);
    return input;
  });
  const status = el("p", { className: "note" }, note);
  let busy = false;
  const run = async () => {
    if (busy || inputs.some((input, i) => !input.value && !fields[i].optional)) return;
    busy = true;
    status.textContent = "Please wait…";
    status.className = "note";
    try {
      await submit(inputs.map((input) => input.value));
    } catch (error) {
      status.textContent = reason(error);
      status.className = "note error";
    }
    busy = false;
  };
  show({
    title,
    back,
    left: { label: "Back", run: back },
    ok: { label: action, run },
    render: (root) =>
      root.append(el("form", {}, ...fields.flatMap(({ label }, i) => [el("label", {}, label), inputs[i]])), status),
  });
}

function beeperEmail(): void {
  form(
    "Beeper",
    [{ label: "Email", type: "email" }],
    "Send code",
    async ([email]) => {
      const sent = await sendCode(email);
      if (sent === "noAccount") throw new Error("There's no Beeper account with this email.");
      if (sent === "failed") throw new Error("Beeper couldn't start the sign-in.");
      beeperCode(sent.request);
    },
    welcome,
    "Beeper emails you a code to sign in with. Samtal is not made by Beeper.",
  );
}

function beeperCode(request: string): void {
  form(
    "Enter the code",
    [{ label: "Code from the email", type: "tel" }],
    "Sign in",
    async ([code]) => {
      const answer = await answerCode(request, code);
      if (answer === "failed") throw new Error("Beeper couldn't sign you in. Try the same code again.");
      if (answer === "spent") throw new Error("That code can't be used any more. Go back and send a new one.");
      if ("triesLeft" in answer) throw new Error(`Wrong code. Tries left: ${answer.triesLeft}.`);
      await open(await login(BEEPER_HOMESERVER, { type: "org.matrix.login.jwt", token: answer.token }));
    },
    beeperEmail,
  );
}

function matrixForm(): void {
  form(
    "Matrix account",
    [{ label: "Server", optional: true }, { label: "Username or @user:server" }, { label: "Password", type: "password" }],
    "Sign in",
    async ([homeserver, user, password]) => {
      const server = effectiveServerInput(homeserver, user);
      if (!server) throw new Error("Which server is the account on?");
      if (isBeeper(server)) return beeperEmail();
      const baseUrl = await resolveServer(server);
      if (!(await takesPassword(baseUrl))) throw new Error("This server doesn't sign in with a password.");
      await open(
        await login(baseUrl, {
          type: "m.login.password",
          identifier: { type: "m.id.user", user: typedMxid(user) ?? user.trim() },
          password,
        }),
      );
    },
    welcome,
  );
}

/**
 * What was in the list last time, while the account loads. A chat chosen here opens when it has: the returned
 * function says which.
 */
function loading(): () => string | undefined {
  const rows = remembered();
  let chosen: string | undefined;
  if (!rows.length) {
    message("Samtal", "Loading your chats… The first time takes longest.");
    return () => undefined;
  }
  const choose = () => {
    chosen = (document.activeElement as HTMLElement).dataset.id;
    if (chosen) document.getElementById("title")!.textContent = "Opening…";
  };
  show({
    title: "Chats · updating",
    ok: { label: "Open", run: choose },
    render: (root) =>
      root.append(
        ...rows.map(({ id, title, about }) => {
          const row = el("button", { className: "row", onclick: choose }, el("b", {}, title), el("span", {}, about || " "));
          row.dataset.id = id;
          return row;
        }),
      ),
  });
  return () => chosen ?? (document.activeElement as HTMLElement | null)?.dataset.id;
}

async function open(session: Session): Promise<void> {
  const before = loading();
  // Loading keeps the processor busy: the screen is painted first.
  await new Promise((resolve) => requestAnimationFrame(() => setTimeout(resolve)));
  try {
    client = await start(session);
  } catch (error) {
    show({
      title: "Couldn't start",
      left: { label: "Sign out", run: () => (localStorage.clear(), location.reload()) },
      right: { label: "Retry", run: () => location.reload() },
      render: (root) => root.append(el("p", { className: "note error" }, reason(error))),
    });
    return;
  }
  // Many events arrive at once during a sync; one redraw covers them.
  let pending = false;
  let cost = 0;
  const changed = () => {
    if (pending) return;
    pending = true;
    // With thousands of chats a redraw costs enough that a busy sync mustn't ask for one after another.
    setTimeout(() => {
      pending = false;
      const began = performance.now();
      onChange?.();
      cost = performance.now() - began;
    }, Math.min(2000, Math.max(200, cost * 10)));
  };
  client.on(RoomEvent.Timeline, changed);
  client.on(RoomEvent.Name, changed);
  client.on(RoomEvent.Receipt, changed);
  client.on(RoomEvent.LocalEchoUpdated, changed);
  client.on(RoomEvent.Redaction, changed);
  client.on(MatrixEventEvent.Decrypted, changed);
  client.on(RoomEvent.Tags, changed);
  client.on(RoomEvent.AccountData, changed);
  client.on(ClientEvent.AccountData, changed);
  client.on(RoomEvent.MyMembership, changed);
  watchContacts(client, changed);
  notify(client, { reading: () => reading, open: openRoom });
  watchCalls(client, {
    takeOver: () => {
      const was = reading;
      const draft = document.querySelector<HTMLInputElement>(".composer input")?.value;
      onChange = reading = undefined;
      stop();
      return () => (was && client.getRoom(was) ? openRoom(was, draft) : chats());
    },
  });
  void syncPush(client);
  // Coming back to the app reads what is on the screen.
  document.addEventListener("visibilitychange", () => !document.hidden && onChange?.());
  // A notification can have started the app, with its chat in the address.
  const wanted = /^#room=(.+)$/.exec(location.hash)?.[1];
  if (wanted) history.replaceState(null, "", location.pathname);
  // The row that was chosen, or had the focus, while loading.
  const chosen = document.getElementById("title")!.textContent === "Opening…";
  const at = before();
  if (!(await isVerified(client))) verify();
  else {
    chats(at);
    if (wanted) openRoom(decodeURIComponent(wanted));
    else if (chosen && at) openRoom(at);
  }
}

function openRoom(roomId: string, draft?: string): void {
  const room = client.getRoom(roomId);
  // A call keeps the screen.
  if (!room || inCall()) return;
  dismiss(roomId);
  if (reading !== roomId) chat(room, ROWS, placer(client)(room)?.archived ?? false, { draft });
}

function verify(): void {
  onChange = reading = undefined;
  menu(
    "Verify this phone",
    [
      ["Compare emojis with another device", () => void verifyByEmoji()],
      ["Type the recovery key", verifyByKey],
      ["Skip for now", () => chats()],
    ],
    () => chats(),
  );
}

async function verifyByEmoji(): Promise<void> {
  let session: Verification | undefined;
  let left = false;
  const cancel = () => {
    left = true;
    session?.cancel();
    verify();
  };
  const screen = (text: string, extra: Partial<Screen> = {}, lines: string[] = []) => {
    if (left) return;
    show({
      title: "Verify this phone",
      back: cancel,
      left: { label: "Cancel", run: cancel },
      render: (root) =>
        root.append(el("p", { className: "note" }, text), ...lines.map((line) => el("p", { className: "note" }, line))),
      ...extra,
    });
  };
  screen("Open Beeper or your other Matrix app and accept the verification request.");
  try {
    session = await verifyWithDevice(client, {
      compare: (sas) => {
        const lines = sas.sas.emoji?.map(([emoji, name]) => `${emoji} ${name}`) ?? [sas.sas.decimal!.join(" ")];
        screen(
          "Same on both devices, in this order?",
          {
            ok: {
              label: "They match",
              run: () => {
                screen("Waiting for the other device…");
                void sas.confirm();
              },
            },
            right: { label: "Differ", run: () => sas.mismatch() },
          },
          lines,
        );
      },
      done: () => {
        if (!left) chats();
      },
      failed: (why) => screen(why),
    });
    if (left) session.cancel();
  } catch (error) {
    screen(reason(error));
  }
}

function verifyByKey(): void {
  form(
    "Recovery key",
    [{ label: "Recovery key or passphrase" }],
    "Verify",
    async ([key]) => {
      await unlock(client, key);
      chats();
    },
    verify,
    "Without this, older encrypted messages stay unreadable.",
  );
}

// Chats

const unread = (room: Room) => room.getUnreadNotificationCount(NotificationCountType.Total) ?? 0;

function chats(focus?: string, limit = ROWS, archived = false): void {
  const screen: Screen = {
    title: archived ? "Archived" : "Chats",
    back: archived ? () => chats() : undefined,
    left: { label: "Options", run: () => options() },
    ok: { label: "Open", run: () => (document.activeElement as HTMLElement).click() },
    render: (root) => {
      const rooms = conversations(client, archived);
      const kept: Row[] = [];
      for (const { room, pinned, unsure } of rooms.slice(0, limit)) {
        const last = lastMessage(room);
        // Only what is drawn is decrypted or asked for.
        if (last?.shouldAttemptDecryption()) void client.decryptEventIfNeeded(last);
        if (unsure) ask(client, room, () => onChange?.());
        const count = unread(room);
        const name = nameOf(client, room);
        const marks = [pinned && "📌", !encrypted(room) && "🔓"].filter(Boolean).join("");
        const about = [bridgeOf(room)?.name, last ? textOf(last, isBridged(room, last)) : ""].filter(Boolean).join(" · ");
        const row = el(
          "button",
          { className: count ? "row unread" : "row", onclick: () => chat(room, limit, archived) },
          el("b", {}, `${marks ? `${marks} ` : ""}${name}${count ? ` (${count})` : ""}`),
          el("span", {}, about || " "),
        );
        row.dataset.id = room.roomId;
        root.append(row);
        const secret = encrypted(room) || last?.isEncrypted();
        kept.push({
          id: room.roomId,
          title: `${marks ? `${marks} ` : ""}${name}`,
          about: secret ? (bridgeOf(room)?.name ?? "") : about,
        });
      }
      if (!archived) remember(kept.slice(0, ROWS));
      if (rooms.length > limit) {
        const more = () => chats(undefined, limit + ROWS, archived);
        root.append(el("button", { className: "row", onclick: more }, el("b", {}, "More chats…")));
      }
      if (!rooms.length) root.append(el("p", { className: "note" }, archived ? "Nothing archived." : "No chats yet."));
    },
  };
  onChange = () => redraw(screen);
  reading = undefined;
  stop();
  show(screen);
  if (focus) document.querySelector<HTMLElement>(`[data-id="${CSS.escape(focus)}"]`)?.focus();
}

function notificationsLabel(): string {
  const state = notificationState();
  return state === "on" ? "Notifications: on" : state === "blocked" ? "Notifications: blocked" : "Notifications: off";
}

function options(focus = 0): void {
  onChange = reading = undefined;
  stop();
  menu(
    "Options",
    [
      ["Archived chats", () => chats(undefined, ROWS, true)],
      [notificationsLabel(), () => void toggleNotifications().then(() => (void syncPush(client), options(1)))],
      ["Verify this phone", verify],
      ["Test calls on this phone", () => location.assign("./calltest/index.html")],
      ["Sign out", () => menu("Sign out?", [["Keep me signed in", () => chats()], ["Sign out", signOut]], () => chats())],
      ["Push check", () => void pushCheck(options)],
    ],
    () => chats(),
  );
  document.querySelectorAll<HTMLElement>("#screen .row")[focus]?.focus();
}

async function signOut(): Promise<void> {
  message("Samtal", "Signing out…");
  dismissAll();
  await forgetPush(client);
  await logout(client);
  location.reload();
}

// A conversation

/** The message that a reply names; asked of the server once, where the chat hasn't kept it. */
function quotedIn(room: Room, eventId: string): MatrixEvent | undefined {
  const here = room.findEventById(eventId);
  if (here) return here;
  const before = quoted.get(eventId);
  if (before !== undefined) return before ?? undefined;
  quoted.set(eventId, null);
  void client
    .fetchRoomEvent(room.roomId, eventId)
    .then(async (raw) => {
      const event = client.getEventMapper()(raw);
      await client.decryptEventIfNeeded(event);
      quoted.set(eventId, event);
      onChange?.();
    })
    .catch(() => {});
}

function chat(room: Room, limit: number, archived: boolean, at: { focus?: string; draft?: string; said?: string } = {}): void {
  stop();
  const input = el("input", { type: "text", placeholder: "Message", value: at.draft ?? "" });
  input.setAttribute("aria-label", "Message");
  const list = el("div", { className: "chat" });
  const status = el("p", { className: "note error" }, at.said ?? "");
  const about = el("p", { className: "note about" });
  let read = "";
  /** The photos and recordings among the messages on the screen, by event. */
  const media = new Map<string, Media>();

  const messages = () => room.getLiveTimeline().getEvents().filter(isMessage);
  const leaveMode = () => {
    const mode = composing.get(room.roomId);
    if (!mode) return false;
    composing.delete(room.roomId);
    if (mode.edit) input.value = mode.before ?? "";
    status.textContent = "";
    draw();
    labels();
    return true;
  };
  const send = () => {
    const text = input.value.trim();
    if (!text) return;
    const most = featuresOf(room)?.maxTextLength;
    if (most && text.length > most) {
      status.textContent = `Too long for this network: ${most} characters at most.`;
      return;
    }
    const mode = composing.get(room.roomId);
    const target = room.findEventById(mode?.edit ?? mode?.reply ?? "");
    composing.delete(room.roomId);
    input.value = mode?.edit ? (mode.before ?? "") : "";
    status.textContent = "";
    // An edit that changes nothing isn't sent.
    if (mode?.edit && (!target || plainText(room, target) === text)) return draw();
    const content = mode?.edit ? editContent(text, target!) : textContent(text, target);
    client.sendMessage(room.roomId, content as any).catch((error) => {
      if (!mode?.edit) input.value ||= text;
      status.textContent = `Not ${mode?.edit ? "edited" : "sent"}: ${reason(error)}`;
    });
    draw();
  };
  const older = async () => {
    status.textContent = "Loading…";
    await client.scrollback(room, 20).then(
      () => (status.textContent = ""),
      (error) => (status.textContent = reason(error)),
    );
    draw();
  };
  const draw = () => {
    const events = messages();
    for (const event of events) if (event.shouldAttemptDecryption()) void client.decryptEventIfNeeded(event);
    const atEnd = list.scrollHeight - list.scrollTop - list.clientHeight < 40;
    const focused = (document.activeElement as HTMLElement | null)?.dataset.id;
    const scrolled = list.scrollTop;
    const reports = deliveries(room);
    media.clear();
    const mode = composing.get(room.roomId);
    const target = mode && room.findEventById(mode.edit ?? mode.reply!);
    // What was being answered or changed has been deleted meanwhile.
    if (mode && target?.isRedacted()) {
      composing.delete(room.roomId);
      if (mode.edit) input.value = mode.before ?? "";
    }
    about.textContent =
      target && !target.isRedacted()
        ? mode!.edit
          ? `✎ Editing: ${plainText(room, target)}`
          : `↩ ${writerOf(room, target).name}: ${writerOf(room, target).text}`
        : "";
    about.hidden = !about.textContent;
    retitle(screen, nameOf(client, room));
    const more = room.getLiveTimeline().getPaginationToken(Direction.Backward);
    const top = el("button", { className: "row older", onclick: older }, "↑ Older messages");
    top.dataset.id = "older";
    list.replaceChildren(
      ...(more ? [top] : []),
      ...events.map((event) => {
        const mine = event.getSender() === client.getUserId();
        const writer = writerOf(room, event);
        const who = mine ? "" : writer.name;
        const time = new Date(event.getTs()).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
        const report = mine ? reports[event.getId()!] : undefined;
        const state =
          event.status === "not_sent" ? " · not sent"
          : event.status ? " · sending"
          : report === "Failed" ? " · Not delivered"
          : report === "Delivered" ? " · Delivered"
          : "";
        const node = el("div", { className: mine ? "msg mine" : "msg", tabIndex: -1 }, writer.text);
        if (event.replyEventId && !event.isRedacted()) {
          const original = quotedIn(room, event.replyEventId);
          const said = original ? writerOf(room, original) : undefined;
          node.prepend(el("span", { className: "quote" }, said ? `${said.name}: ${said.text}` : "Reply to an earlier message"));
        }
        const edited = event.replacingEvent() && !event.isRedacted() ? " · edited" : "";
        node.append(el("small", {}, `${who ? `${who} · ` : ""}${time}${edited}${state}`));
        const reactions = event.isRedacted() ? [] : reactionsOf(client, room, event.getId()!);
        if (reactions.length) {
          const chips = reactions.map((one) => el("span", { className: one.mine ? "on" : "" }, `${one.key} ${one.senders.length}`));
          node.append(el("span", { className: "reactions" }, ...chips));
        }
        node.dataset.id = event.getId();
        const found = mediaOf(event, isBridged(room, event));
        if (found) {
          media.set(event.getId()!, found);
          node.dataset.media = found.kind;
          if (found.kind === "audio") node.append(el("span", { className: "player" }, playerLine(event.getId()!)));
        }
        return node;
      }),
    );
    // What is being read stays where it is when something new arrives.
    if (focused) {
      list.querySelector<HTMLElement>(`[data-id="${CSS.escape(focused)}"]`)?.focus({ preventScroll: true });
      list.scrollTop = scrolled;
    } else if (atEnd) list.scrollTop = list.scrollHeight;
    const last = events.at(-1);
    if (!document.hidden) dismiss(room.roomId);
    if (last && !last.status && last.getId() !== read && !document.hidden) {
      read = last.getId()!;
      client.sendReadReceipt(last).catch(() => {});
    }
  };
  const back = () => {
    if (leaveMode()) return;
    chats(room.roomId, limit, archived);
  };
  /** The message that has the focus, by its event. */
  const chosen = () => {
    const node = document.activeElement as HTMLElement | null;
    return node?.classList.contains("msg") ? node.dataset.id : undefined;
  };
  const reopen = (focus?: string, said?: string) => chat(room, limit, archived, { focus, draft: input.value, said });
  const actions = (eventId: string) => {
    onChange = undefined;
    stop();
    openActions({
      client,
      room,
      eventId,
      back: (said) => reopen(eventId, said),
      // It may by then be another screen of the same chat, whose draft must stay.
      note: (said) => reading === room.roomId && noted?.roomId === room.roomId && noted.say(said),
      reply: () => {
        const mode = composing.get(room.roomId);
        if (mode?.edit) input.value = mode.before ?? "";
        composing.set(room.roomId, { reply: eventId });
        reopen();
      },
      edit: () => {
        const mode = composing.get(room.roomId);
        const before = mode?.edit ? mode.before : input.value;
        const event = room.findEventById(eventId);
        if (!event) return reopen(eventId);
        composing.set(room.roomId, { edit: eventId, before });
        input.value = plainText(room, event);
        reopen();
      },
    });
  };
  /** What OK does with the message that has the focus. */
  const opener = (): Screen["ok"] => {
    const id = chosen();
    if ((document.activeElement as HTMLElement | null)?.dataset.id === "older") return { label: "Load", run: older };
    if (!id) return;
    const found = media.get(id);
    if (found?.kind === "audio") return { label: playing(id) ? "Pause" : "Play", run: () => void toggle(client, id, found) };
    if (found) return { label: "View", run: () => void photo(found, () => reopen(id)) };
    return { label: "Actions", run: () => actions(id) };
  };
  const screen: Screen = {
    title: nameOf(client, room),
    back,
    get left() {
      const id = chosen();
      if (id) return { label: "Actions", run: () => actions(id) };
      return composing.has(room.roomId) ? { label: "Cancel", run: leaveMode } : { label: "Older", run: older };
    },
    get ok() {
      return document.activeElement === input
        ? { label: composing.get(room.roomId)?.edit ? "Save" : "Send", run: send }
        : opener();
    },
    get right() {
      if (!callable(room)) return { label: "Chats", run: back };
      return { label: "Call", run: () => callMenu(client, room, () => chat(room, limit, archived, { draft: input.value })) };
    },
    // The green key dials straight away, as on any phone.
    get call() {
      return callable(room) ? { label: "Call", run: () => void placeCall(client, room, false) } : undefined;
    },
    render: (root) => {
      // E2E-2: what is not encrypted says so above the message box.
      const warning = encrypted(room) ? [] : [el("p", { className: "note" }, "🔓 Not encrypted")];
      root.append(list, status, ...warning, about, el("div", { className: "composer" }, input));
    },
  };
  onChange = draw;
  reading = room.roomId;
  noted = { roomId: room.roomId, say: (text) => (status.textContent = text) };
  show(screen);
  draw();
  list.scrollTop = list.scrollHeight;
  // The list asks for a few messages of each chat; an opened one gets a screenful.
  if (messages().length < 8 && room.getLiveTimeline().getPaginationToken(Direction.Backward)) {
    void client.scrollback(room, 20).then(
      () => isShowing(screen) && draw(),
      (error) => (status.textContent = reason(error)),
    );
  }
  const wanted = at.focus && list.querySelector<HTMLElement>(`[data-id="${CSS.escape(at.focus)}"]`);
  if (wanted) wanted.focus();
  else input.focus();
  // A reaction taken back or a message deleted leaves the focus where it was; say what the keys do now.
  labels();
  onPlayer(() => {
    if (!isShowing(screen)) return;
    for (const node of list.querySelectorAll<HTMLElement>('[data-media="audio"]')) {
      node.querySelector(".player")!.textContent = playerLine(node.dataset.id!);
    }
    labels();
  });
}

async function photo(media: Media, back: () => void): Promise<void> {
  onChange = reading = undefined;
  const status = el("p", { className: "note" }, "Loading…");
  let url: string | undefined;
  let left = false;
  const leave = () => {
    left = true;
    if (url) URL.revokeObjectURL(url);
    back();
  };
  show({
    title: "Photo",
    back: leave,
    left: { label: "Back", run: leave },
    render: (root) => root.append(status),
  });
  const failed = (why: string) => {
    status.textContent = why;
    status.className = "note error";
  };
  try {
    const blob = await fetchImage(client, media);
    if (left) return;
    url = URL.createObjectURL(blob);
    const image = el("img", { className: "photo", alt: "Photo", src: url });
    image.onerror = () => (image.replaceWith(status), failed("This phone can't show this picture."));
    status.replaceWith(image);
  } catch (error) {
    failed(reason(error));
  }
}

const session = savedSession();
if (session) void open(session);
else welcome();
