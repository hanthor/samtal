import {
  ClientEvent,
  Direction,
  HttpApiEvent,
  type MatrixClient,
  type MatrixEvent,
  MatrixEventEvent,
  NotificationCountType,
  type Room,
  RoomEvent,
} from "matrix-js-sdk";

import { attachMenu, confirmPhoto } from "./attach.ts";
import { type Shared, takeShared } from "./share.ts";
import { actionsOf, editContent, featuresOf, plainText, reactionsOf, textContent, toggleReaction } from "./actions.ts";
import { callMenu, hangUp, inCall, placeCall, watchCalls } from "./call-ui.ts";
import { callable } from "./call-rules.ts";
import type { First } from "./boot.ts";
import { breathe } from "./breathe.ts";
import { botOf, bridgeOf, deliveries, encrypted, isBridged, nameOf, textOf, writerOf } from "./chats.ts";
import { watchContacts } from "./contacts.ts";
import { placer } from "./inbox.ts";
import { openActions } from "./message-ui.ts";
import { ask, isMessage, lastMessage } from "./recency.ts";
import { isVerified, login, logout, resolveServer, savedSession, type Session, start, takesPassword, unlock } from "./matrix";
import { answerCode, BEEPER_HOMESERVER, sendCode } from "./rules/beeper.ts";
import { effectiveServerInput, isBeeper, typedMxid } from "./rules/servers.ts";
import { clockTime } from "./rules/time.ts";
import { fetchImage, type Media, mediaOf } from "./media.ts";
import { dismiss, dismissAll, notificationState, notify, toggleNotifications } from "./notify.ts";
import { checkPush, forgetPush, syncPush, testPush } from "./push.ts";
import { faster, onPlayer, playerLine, playing, rewind, stop, toggle } from "./player.ts";
import { type Verification, verifyWithDevice } from "./verify.ts";
import { keepSnapshot } from "./saver.ts";
import { sendQueued } from "./sending.ts";
import { drafts, focusedQueued, openDrafts, outbox, queuedBubble, queuedKeys, savedBubble, when } from "./queue.ts";
import type { Outbox } from "./outbox.ts";
import type { Message } from "./snapshot.ts";
import { el, hint, isShowing, kaios, labels, redraw, retitle, type Screen, show, showLast } from "./ui";
import { wipe } from "./vault.ts";
import { fill, grow, listing, search, want, watchWindow } from "./window.ts";

/** How many rows are drawn at once: an account on Beeper can have thousands of chats. */
const ROWS = 40;

let client: MatrixClient;
let queue: Outbox;
let flush: () => void = () => {};
/** The messages that were saved of a chat, for one that has only a few loaded. */
let saved: (roomId: string) => Message[] = () => [];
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

export function welcome(): void {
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

export async function open(session: Session, first?: First): Promise<void> {
  // The first sign-in has no first screen.
  if (!first) message("Samtal", "Loading your chats… The first time takes longest.");
  saved = first?.saved ?? (() => []);
  queue = outbox(session.userId);
  void openDrafts(session.userId);
  // Loading keeps the processor busy: the screen is painted first.
  await new Promise((resolve) => requestAnimationFrame(() => setTimeout(resolve)));
  try {
    await start(session, {
      decrypt: first?.decrypt,
      made: (made) => {
        client = made;
        client.once(HttpApiEvent.SessionLoggedOut, () => ended(first));
      },
      trouble: () => cantStart("Can't reach the server", "Still trying. Your chats open when it answers."),
    });
  } catch (error) {
    first?.leave();
    cantStart("Couldn't start", reason(error));
    return;
  }
  // Many events arrive at once during a sync; one redraw covers them.
  let pending = false;
  let cost = 0;
  const changed = (roomId?: string) => {
    // A chat on the screen shows nothing of another chat, and a hidden app shows nothing at
    // all: most of a busy sync is other chats, and redrawing for them only kept the keys
    // waiting (modelled: over 90% of in-chat redraws). Coming back redraws, below; the list
    // of chats, which shows them all, still redraws for any of them. What has no room (the
    // account's own data, the contacts) can change what any screen shows, so it redraws.
    if (document.hidden || (reading && roomId && roomId !== reading)) return;
    if (pending) return;
    pending = true;
    // With thousands of chats a redraw costs enough that a busy sync mustn't ask for one after another.
    setTimeout(() => {
      pending = false;
      if (document.hidden) return;
      const began = performance.now();
      onChange?.();
      cost = performance.now() - began;
    }, Math.min(2000, Math.max(200, cost * 10)));
  };
  client.on(RoomEvent.Timeline, (_event, room) => changed(room?.roomId));
  client.on(RoomEvent.Name, (room) => changed(room.roomId));
  client.on(RoomEvent.Receipt, (_event, room) => changed(room.roomId));
  client.on(RoomEvent.LocalEchoUpdated, (_event, room) => changed(room.roomId));
  client.on(RoomEvent.Redaction, (_event, room) => changed(room.roomId));
  client.on(MatrixEventEvent.Decrypted, (event) => changed(event.getRoomId()));
  client.on(RoomEvent.Tags, (_event, room) => changed(room.roomId));
  client.on(RoomEvent.AccountData, (_event, room) => changed(room.roomId));
  client.on(ClientEvent.AccountData, () => changed());
  client.on(RoomEvent.MyMembership, (room) => changed(room.roomId));
  watchContacts(client, changed);
  watchWindow(client, changed);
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
  queue.onChange(() => !document.hidden && (reading ? onChange?.() : changed()));
  flush = sendQueued(client, queue);
  keepSnapshot(client);
  const verified = await isVerified(client);
  // Where the person is on the first screen, or a notification's chat where there was none.
  const was = first?.leave() ?? { room: undefined, focus: undefined, selection: undefined };
  const hash = /^#room=(.+)$/.exec(location.hash)?.[1];
  if (hash) history.replaceState(null, "", location.pathname);
  const room = was.room ?? (hash && decodeURIComponent(hash));
  // Someone in the middle of a chat is not taken out of it; Options has it too.
  if (!verified && !was.room) return verify();
  navigator.serviceWorker?.addEventListener("message", (event) => {
    if (event.data?.share) void receiveShare();
    // A push while the page is alive: the sync that is backing off after a failure is tried at once.
    if (event.data?.retry) {
      client.retryImmediately();
      flush();
    }
  });
  chats(was.focus);
  if (room) {
    await openRoom(room);
    const input = document.querySelector<HTMLInputElement>(".composer input");
    if (input && was.selection) input.setSelectionRange(...was.selection);
  }
  // Last, so that going back to where the person was doesn't take the choice of chat off the screen.
  await receiveShare();
}

function cantStart(title: string, text: string): void {
  show({
    title,
    // What the encryption stored goes too: another sign-in could not use it, and would fail on it.
    left: { label: "Sign out", run: signOut },
    right: { label: "Retry", run: () => location.reload() },
    render: (root) => root.append(el("p", { className: "note error" }, text)),
  });
}

/** Signed out from another device, or by the server: what was saved goes, and nothing can be brought up to date. */
function ended(first?: First): void {
  first?.leave();
  hangUp();
  stop();
  onChange = reading = undefined;
  showLast({
    title: "Signed out",
    ok: { label: "Sign in", run: signOut },
    render: (root) =>
      root.append(
        el("p", { className: "note" }, "This phone was signed out from another device or by the server. Sign in again to see your chats."),
      ),
  });
  dismissAll();
  void wipe();
}

async function openRoom(roomId: string, draft?: string): Promise<void> {
  await want([roomId]);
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

/** A list is being lengthened. */
let lengthening = false;

function chats(focus?: string, limit = ROWS, archived = false): void {
  const screen: Screen = {
    title: archived ? "Archived" : "Chats",
    // The inbox has no Back of its own: KaiOS's takes the app home and leaves it running.
    back: archived ? () => chats() : undefined,
    left: { label: "Options", run: () => options() },
    ok: { label: "Open", run: () => (document.activeElement as HTMLElement).click() },
    render: (root) => {
      const { entries: rooms, more } = listing(client, archived);
      for (const { room, pinned, unsure } of rooms.slice(0, limit)) {
        const last = lastMessage(room);
        // Only what is drawn is decrypted or asked for.
        if (last?.shouldAttemptDecryption()) void client.decryptEventIfNeeded(last);
        if (unsure) ask(client, room, () => onChange?.());
        const count = unread(room);
        const bridge = bridgeOf(room);
        const name = nameOf(client, room, bridge);
        const marks = [pinned && "📌", !encrypted(room) && "🔓"].filter(Boolean).join("");
        const waiting = queue.items(room.roomId);
        const draft = drafts.of(room.roomId);
        const about = waiting.length
          ? `✎ ${waiting.length} ${waiting.some((one) => one.failed) ? "not sent" : "waiting to send"}`
          : draft
            ? `Draft: ${draft.text}`
            : [bridge?.name, last ? textOf(last, isBridged(last, bridge?.botId ?? null)) : ""].filter(Boolean).join(" · ");
        const row = el(
          "button",
          { className: count ? "row unread" : "row", onclick: () => chat(room, limit, archived) },
          el("time", {}, when(draft?.at ?? last?.getTs())),
          el("b", {}, `${marks ? `${marks} ` : ""}${name}${count ? ` (${count})` : ""}`),
          el("span", {}, about || " "),
        );
        row.dataset.id = room.roomId;
        root.append(row);
      }
      if (rooms.length > limit || more) {
        // Reaching the end of the list lengthens it.
        const longer = async () => {
          if (lengthening) return;
          lengthening = true;
          const last = rooms[Math.min(limit, rooms.length) - 1]?.room.roomId;
          if (rooms.length <= limit) await grow(client, archived).catch(() => {});
          lengthening = false;
          if (isShowing(screen)) chats(last, limit + ROWS, archived);
        };
        root.append(el("button", { className: "row", onclick: () => void longer(), onfocus: () => void longer() }, el("b", {}, "More chats…")));
      }
      // Fewer than a screenful and older ones to come: the account has changed since the launch.
      if (more && rooms.length < 8 && !lengthening) {
        lengthening = true;
        void grow(client, archived).finally(() => {
          lengthening = false;
          onChange?.();
        });
      }
      if (!rooms.length && !more) root.append(el("p", { className: "note" }, archived ? "Nothing archived." : "No chats yet."));
    },
  };
  onChange = () => redraw(screen);
  reading = undefined;
  // Leaving a chat is when its draft is done with.
  void drafts.flush();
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
      ["Archived chats", () => void fill(client, true).then(() => chats(undefined, ROWS, true))],
      [notificationsLabel(), () => void toggleNotifications().then(() => (void syncPush(client), options(1)))],
      ["Find a chat", () => find()],
      ["Verify this phone", verify],
      ["Test calls on this phone", () => location.assign("./calltest/index.html")],
      ["Sign out", () => menu(signOutQuestion(), [["Keep me signed in", () => chats()], ["Sign out", signOut]], () => chats())],
      ["Push check", () => void pushCheck(options)],
      ...(kaios() ? [["Close Samtal", () => window.close()] as [string, () => void]] : []),
    ],
    () => chats(),
  );
  document.querySelectorAll<HTMLElement>("#screen .row")[focus]?.focus();
}

/** What else the search of chats is used for: choosing where something goes. */
interface Picking {
  title: string;
  note: string;
  back: () => void;
  choose: (roomId: string) => void;
}

/** Chats by name, those that haven't been made among them. */
function find(text = "", picking?: Picking): void {
  onChange = reading = undefined;
  stop();
  const input = el("input", { type: "text", placeholder: "Name of a chat", value: text });
  input.setAttribute("aria-label", "Name of a chat");
  const results = el("div", {});
  let rows: HTMLElement[] = [];
  const open = async (roomId: string) => {
    await want([roomId]);
    const room = client.getRoom(roomId);
    if (picking) return room && !inCall() ? picking.choose(roomId) : undefined;
    // Back goes to what was found.
    if (room && !inCall()) chat(room, ROWS, placer(client)(room)?.archived ?? false, { from: () => find(input.value) });
  };
  const draw = () => {
    // Something being shared most often goes to a recent chat: those, until a name is typed.
    const found =
      picking && !input.value.trim()
        ? listing(client, false).entries.map(({ room }) => ({ id: room.roomId, name: nameOf(client, room), archived: false }))
        : search(client, input.value);
    // A row that is still found stays in the page: taken out, it would lose the focus, or the press that is on it.
    const before = new Map(rows.map((row) => [`${row.dataset.id} ${row.textContent}`, row]));
    rows = found.slice(0, ROWS).map((one) => {
      const row = el("button", { className: "row", onclick: () => void open(one.id) }, el("b", {}, one.name));
      if (one.archived) row.append(el("span", {}, "Archived"));
      row.dataset.id = one.id;
      return before.get(`${one.id} ${row.textContent}`) ?? row;
    });
    for (const node of [...results.children]) if (!rows.includes(node as HTMLElement)) node.remove();
    rows.forEach((row, i) => results.children[i] !== row && results.insertBefore(row, results.children[i] ?? null));
    if (found.length > ROWS) results.append(el("p", { className: "note" }, `${found.length - ROWS} more: type more of the name.`));
    if (input.value.trim() && !found.length) results.append(el("p", { className: "note" }, "No chat has that in its name."));
  };
  let later: ReturnType<typeof setTimeout> | undefined;
  input.oninput = () => {
    clearTimeout(later);
    // Names and places are remembered (window.ts), so a search is cheap enough to answer a
    // letter almost as it is typed, however many chats are cold: 50ms, not the 300ms a scan
    // of thousands of cold chats once needed. The first letter of a launch still works the
    // names out once.
    later = setTimeout(draw, 50);
  };
  const back = picking?.back ?? (() => chats());
  show({
    title: picking?.title ?? "Find a chat",
    back,
    left: { label: "Back", run: back },
    ok: {
      label: picking ? "Select" : "Open",
      run: () => (document.activeElement === input ? results.querySelector<HTMLElement>(".row") : (document.activeElement as HTMLElement))?.click(),
    },
    render: (root) =>
      root.append(...(picking ? [el("p", { className: "note about" }, picking.note)] : []), el("div", { className: "composer" }, input), results),
  });
  draw();
  input.focus();
}

/** What another app shared: which chat, and for a photo, a look at it before it goes. Nothing is sent unasked. */
async function receiveShare(): Promise<void> {
  // A call keeps the screen, and what was shared waits.
  if (inCall()) return;
  const shared = await takeShared();
  if (shared) shareTo(shared);
}

function shareTo({ files, text }: Shared): void {
  const count = files.length;
  find("", {
    title: "Share to",
    note: count ? (count === 1 ? "1 photo" : `${count} photos`) : text,
    back: () => chats(),
    choose: (roomId) => {
      const room = client.getRoom(roomId)!;
      // Words go into the message box, to be looked over and sent from there.
      if (text) drafts.set(roomId, [drafts.get(roomId), text].filter(Boolean).join(" "));
      const done = () => void openRoom(roomId);
      const to = { client, room, queue, flush, back: done };
      const photo = (i: number): void => {
        const next = i + 1 < count ? () => photo(i + 1) : done;
        void confirmPhoto(to, files[i], next, count > 1 ? `Send photo ${i + 1} of ${count}` : undefined);
      };
      if (count) photo(0);
      else done();
    },
  });
}

function signOutQuestion(): string {
  const unsent = queue.items().length;
  return unsent ? `Sign out? ${unsent} unsent ${unsent === 1 ? "message is" : "messages are"} lost` : "Sign out?";
}

async function signOut(): Promise<void> {
  message("Samtal", "Signing out…");
  client.removeAllListeners(HttpApiEvent.SessionLoggedOut);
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

function chat(
  room: Room,
  limit: number,
  archived: boolean,
  at: { focus?: string; draft?: string; said?: string; from?: () => void } = {},
): void {
  stop();
  const input = el("input", { type: "text", placeholder: "Message", value: at.draft ?? drafts.get(room.roomId) ?? "" });
  input.setAttribute("aria-label", "Message");
  input.oninput = () => composing.get(room.roomId)?.edit || drafts.set(room.roomId, input.value);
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
    if (!mode?.edit) {
      drafts.delete(room.roomId);
      // A new message goes through the outbox, which keeps it until the server has it.
      const replyTo = target && { id: target.getId()!, sender: target.getSender()! };
      void queue.add({ roomId: room.roomId, text, encrypted: encrypted(room), ...(replyTo && { replyTo }) }).then(flush);
      list.scrollTop = list.scrollHeight;
      return draw();
    }
    // An edit that changes nothing isn't sent.
    if (!target || plainText(room, target) === text) return draw();
    client.sendMessage(room.roomId, editContent(text, target) as any).catch((error) => {
      status.textContent = `Not edited: ${reason(error)}`;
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
    // The room's bridge, parsed once for the draw, not once per message in it; senders' names
    // remembered for the draw likewise.
    const botId = botOf(room);
    const names = new Map<string, string>();
    const reports = deliveries(room, botId);
    const myId = client.getUserId();
    media.clear();
    const mode = composing.get(room.roomId);
    const target = mode && room.findEventById(mode.edit ?? mode.reply!);
    // What was being answered or changed has been deleted meanwhile.
    if (mode && target?.isRedacted()) {
      composing.delete(room.roomId);
      if (mode.edit) input.value = mode.before ?? "";
    }
    const answering = target && !target.isRedacted() && !mode!.edit ? writerOf(room, target, botId, names) : undefined;
    about.textContent =
      target && !target.isRedacted()
        ? mode!.edit
          ? `✎ Editing: ${plainText(room, target)}`
          : `↩ ${answering!.name}: ${answering!.text}`
        : "";
    about.hidden = !about.textContent;
    retitle(screen, nameOf(client, room));
    const more = room.getLiveTimeline().getPaginationToken(Direction.Backward);
    const top = el("button", { className: "row older", onclick: older }, "↑ Older messages");
    top.dataset.id = "older";
    // What was on the first screen stays while the chat has less than that loaded.
    const kept = events.length < 8 ? saved(room.roomId) : [];
    const joins = kept.findIndex((one) => one.id === events[0]?.getId());
    const sent = new Set(events.flatMap((event) => [event.getTxnId(), event.getUnsigned().transaction_id]));
    list.replaceChildren(
      ...(more ? [top] : []),
      ...kept.slice(0, Math.max(joins, 0)).map(savedBubble),
      ...events.map((event) => {
        const mine = event.getSender() === myId;
        const writer = writerOf(room, event, botId, names);
        const who = mine ? "" : writer.name;
        const time = clockTime(event.getTs());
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
          const said = original ? writerOf(room, original, botId, names) : undefined;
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
        const found = mediaOf(event, isBridged(event, botId));
        if (found) {
          media.set(event.getId()!, found);
          node.dataset.media = found.kind;
          if (found.kind === "audio") node.append(el("span", { className: "player" }, playerLine(event.getId()!)));
        }
        return node;
      }),
      ...queue.items(room.roomId).filter((one) => !sent.has(one.txnId)).map((one) => queuedBubble(queue, one)),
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
    if (at.from) return at.from();
    chats(room.roomId, limit, archived);
  };
  /** The message that has the focus, by its event. */
  const chosen = () => {
    const node = document.activeElement as HTMLElement | null;
    // Only a message the SDK has: not one still to be sent, or one shown from what was saved.
    return node?.classList.contains("msg") && room.findEventById(node.dataset.id!) ? node.dataset.id : undefined;
  };
  const reopen = (focus?: string, said?: string) => chat(room, limit, archived, { focus, draft: input.value, said, from: at.from });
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
  const attach = () => {
    onChange = reading = undefined;
    stop();
    attachMenu({ client, room, queue, flush, back: () => reopen() }, () => void older());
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
      const one = focusedQueued(queue);
      if (one) return queuedKeys(queue, one, flush).left;
      const id = chosen();
      if (id) return { label: "Actions", run: () => actions(id) };
      return composing.has(room.roomId) ? { label: "Cancel", run: leaveMode } : { label: "Add", run: attach };
    },
    get ok() {
      const one = focusedQueued(queue);
      if (one) return queuedKeys(queue, one, flush).ok;
      return document.activeElement === input
        ? { label: composing.get(room.roomId)?.edit ? "Save" : "Send", run: send }
        : opener();
    },
    // On a recording, Left goes back a little and Right changes the speed.
    key: (key) => {
      const id = chosen();
      if (!id || media.get(id)?.kind !== "audio") return false;
      if (key === "ArrowLeft") return rewind(id), true;
      if (key !== "ArrowRight") return false;
      const speed = faster();
      if (!playerLine(id)) hint(`Speed ${speed}×`);
      return true;
    },
    get right() {
      if (!callable(room)) return { label: "Chats", run: back };
      return { label: "Call", run: () => callMenu(client, room, () => chat(room, limit, archived, { draft: input.value, from: at.from })) };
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
