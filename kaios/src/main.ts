import {
  HttpApiEvent,
  type MatrixClient,
  type MatrixEvent,
  MatrixEventEvent,
  NotificationCountType,
  type Room,
  RoomEvent,
} from "matrix-js-sdk";

import "./style.css";
import { accountOf, beeperAccount, bridgeOf, deliveries, encrypted, isBridged, nameOf, stateOf, textOf, writerOf } from "./chats.ts";
import { callable, listen, place } from "./calls.ts";
import { callScreen, type VoiceCall } from "./callscreen.ts";
import { clientFor, isVerified, login, logout, resolveServer, savedSession, type Session, start, takesPassword, unlock } from "./matrix";
import { answerCode, BEEPER_HOMESERVER, sendCode } from "./rules/beeper.ts";
import { effectiveServerInput, isBeeper, typedMxid } from "./rules/servers.ts";
import { el, redraw, type Screen, show } from "./ui";

/** How many rows are drawn at once: an account on Beeper can have thousands of chats. */
const ROWS = 40;

let client: MatrixClient;
/** The server no longer knows this session: its notice stays, whatever was still on its way to another screen. */
let signedOut = false;
let onChange: (() => void) | undefined;
let call: VoiceCall | undefined;

function message(title: string, text: string): void {
  show({ title, render: (root) => root.append(el("p", { className: "note" }, text)) });
}

const reason = (error: unknown) => (error instanceof Error ? error.message : String(error));

// Sign in

function welcome(): void {
  onChange = undefined;
  menu("Samtal", [
    ["Beeper", () => beeperEmail()],
    ["Matrix account", () => matrixForm()],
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

async function open(session: Session): Promise<void> {
  message("Samtal", "Loading your chats… The first time takes longest.");
  client = clientFor(session);
  client.on(HttpApiEvent.SessionLoggedOut, ended);
  try {
    await start(client, () => cantStart("Can't reach the server", "Still trying. Your chats open when it answers."));
  } catch (error) {
    cantStart("Couldn't start", reason(error));
    return;
  }
  // Many events arrive at once during a sync; one redraw covers them.
  let pending = false;
  const changed = () => {
    if (pending) return;
    pending = true;
    setTimeout(() => ((pending = false), onChange?.()), 200);
  };
  client.on(RoomEvent.Timeline, changed);
  client.on(RoomEvent.Name, changed);
  client.on(RoomEvent.Receipt, changed);
  client.on(RoomEvent.LocalEchoUpdated, changed);
  client.on(MatrixEventEvent.Decrypted, changed);
  client.on(RoomEvent.Tags, changed);
  client.on(RoomEvent.AccountData, changed);
  listen(client, (incoming, room) => onCall(incoming, room));
  if (await isVerified(client)) chats();
  else verify();
}

function cantStart(title: string, text: string): void {
  if (signedOut) return;
  show({
    title,
    left: { label: "Sign out", run: signOut },
    right: { label: "Retry", run: () => location.reload() },
    render: (root) => root.append(el("p", { className: "note error" }, text)),
  });
}

/** Signed out from another device, or by the server. The chats here can't be brought up to date any more. */
function ended(): void {
  if (signedOut) return;
  signedOut = true;
  onChange = undefined;
  call?.hangUp();
  show({
    title: "Signed out",
    ok: { label: "Sign in", run: signOut },
    render: (root) =>
      root.append(
        el("p", { className: "note" }, "This phone was signed out from another device or by the server. Sign in again to see your chats."),
      ),
  });
}

function verify(): void {
  if (signedOut) return;
  onChange = undefined;
  form(
    "Verify this phone",
    [{ label: "Recovery key or passphrase" }],
    "Verify",
    async ([key]) => {
      await unlock(client, key);
      chats();
    },
    () => chats(),
    "Without this, older encrypted messages stay unreadable. Back skips it.",
  );
}

// Chats

const MESSAGE_TYPES = new Set(["m.room.message", "m.room.encrypted", "m.sticker", "m.call.invite"]);

/** Messages only: membership changes, reactions and edits don't get a line of their own. */
const isMessage = (event: MatrixEvent) =>
  MESSAGE_TYPES.has(event.getType()) && !event.isRelation("m.replace") && !event.isRelation("m.annotation");

function messagesOf(room: Room): MatrixEvent[] {
  return room.getLiveTimeline().getEvents().filter(isMessage);
}

/** The list's preview is the last message only: look from the end instead of filtering the whole timeline for it. */
function lastMessageOf(room: Room): MatrixEvent | undefined {
  const events = room.getLiveTimeline().getEvents();
  for (let i = events.length - 1; i >= 0; i--) if (isMessage(events[i])) return events[i];
  return undefined;
}

const unread = (room: Room) => room.getUnreadNotificationCount(NotificationCountType.Total) ?? 0;

function chats(focus?: string, limit = ROWS, archived = false): void {
  if (signedOut) return;
  const screen: Screen = {
    title: archived ? "Archived" : "Chats",
    back: archived ? () => chats() : undefined,
    left: { label: "Options", run: () => options() },
    ok: { label: "Open", run: () => (document.activeElement as HTMLElement).click() },
    render: (root) => {
      // Once for the redraw, not once per room: the account's own facts, and each room's last-active time, which
      // the sort would otherwise ask for again at every comparison.
      const account = accountOf(client);
      const rooms = client
        .getVisibleRooms()
        .filter((room) => room.getMyMembership() === "join" && !room.isSpaceRoom())
        .map((room) => {
          const at = room.getLastActiveTimestamp();
          return { room, at, state: stateOf(room, account, at) };
        })
        .filter(({ state }) => !state.hidden && state.archived === archived)
        .sort((a, b) => Number(b.state.pinned) - Number(a.state.pinned) || b.at - a.at);
      for (const { room, state } of rooms.slice(0, limit)) {
        const last = lastMessageOf(room);
        const count = unread(room);
        const bridge = bridgeOf(room);
        const name = nameOf(client, room, bridge, account.beeper);
        const marks = [state.pinned && "📌", !encrypted(room) && "🔓"].filter(Boolean).join("");
        const about = [bridge?.name, last ? textOf(last, isBridged(last, bridge?.botId ?? null)) : ""].filter(Boolean).join(" · ");
        const row = el(
          "button",
          { className: count ? "row unread" : "row", onclick: () => chat(room, limit, archived) },
          el("b", {}, `${marks ? `${marks} ` : ""}${name}${count ? ` (${count})` : ""}`),
          el("span", {}, about || " "),
        );
        row.dataset.id = room.roomId;
        root.append(row);
      }
      if (rooms.length > limit) {
        const more = () => chats(undefined, limit + ROWS, archived);
        root.append(el("button", { className: "row", onclick: more }, el("b", {}, "More chats…")));
      }
      if (!rooms.length) root.append(el("p", { className: "note" }, archived ? "Nothing archived." : "No chats yet."));
    },
  };
  onChange = () => redraw(screen);
  show(screen);
  if (focus) document.querySelector<HTMLElement>(`[data-id="${CSS.escape(focus)}"]`)?.focus();
}

function options(): void {
  onChange = undefined;
  menu(
    "Options",
    [
      ["Archived chats", () => chats(undefined, ROWS, true)],
      ["Verify this phone", verify],
      ["Sign out", () => menu("Sign out?", [["Keep me signed in", () => chats()], ["Sign out", signOut]], () => chats())],
    ],
    () => chats(),
  );
}

async function signOut(): Promise<void> {
  message("Samtal", "Signing out…");
  await logout(client);
  location.reload();
}

function onCall(started: VoiceCall, room: Room): void {
  call = started;
  callScreen(started, nameOf(client, room, null, beeperAccount(client)));
}

// A conversation

function chat(room: Room, limit: number, archived: boolean): void {
  const input = el("input", { type: "text", placeholder: "Message" });
  input.setAttribute("aria-label", "Message");
  const list = el("div", { className: "chat" });
  const status = el("p", { className: "note error" });
  let read = "";

  const send = () => {
    const text = input.value.trim();
    if (!text) return;
    input.value = "";
    status.textContent = "";
    client.sendTextMessage(room.roomId, text).catch((error) => {
      input.value ||= text;
      status.textContent = `Not sent: ${reason(error)}`;
    });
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
    const events = messagesOf(room);
    const atEnd = list.scrollHeight - list.scrollTop - list.clientHeight < 40;
    const focused = (document.activeElement as HTMLElement | null)?.dataset.id;
    // Where on the screen the focused message is, which may be read halfway.
    const offset = focused ? (document.activeElement as HTMLElement).offsetTop - list.scrollTop : 0;
    // The room's bridge, parsed once for the draw, not once per message in it.
    const botId = bridgeOf(room)?.botId ?? null;
    const reports = deliveries(room, botId);
    const myId = client.getUserId();
    list.replaceChildren(
      ...events.map((event) => {
        const mine = event.getSender() === myId;
        const writer = writerOf(room, event, botId);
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
        node.append(el("small", {}, `${who ? `${who} · ` : ""}${time}${state}`));
        node.dataset.id = event.getId();
        return node;
      }),
    );
    const again = focused && list.querySelector<HTMLElement>(`[data-id="${CSS.escape(focused)}"]`);
    if (again) {
      again.focus({ preventScroll: true });
      list.scrollTop = again.offsetTop - offset;
    } else if (atEnd) list.scrollTop = list.scrollHeight;
    const last = events.at(-1);
    if (last && !last.status && last.getId() !== read && !document.hidden) {
      read = last.getId()!;
      client.sendReadReceipt(last).catch(() => {});
    }
  };
  const back = () => chats(room.roomId, limit, archived);
  const ringUp = () => {
    status.textContent = "";
    const started = place(client, room);
    if (started) onCall(started, room);
    else status.textContent = "This phone can't make calls.";
  };
  const more = () =>
    menu(
      "Options",
      [
        ["Voice call", () => (show(screen), ringUp())],
        ["Older messages", () => (show(screen), void older())],
      ],
      () => show(screen),
    );
  const screen: Screen = {
    title: nameOf(client, room, bridgeOf(room), beeperAccount(client)),
    back,
    left: callable(room) ? { label: "Options", run: more } : { label: "Older", run: older },
    ok: { label: "Send", run: send },
    right: { label: "Chats", run: back },
    call: callable(room) ? ringUp : undefined,
    render: (root) => {
      // E2E-2: what is not encrypted says so above the message box.
      const warning = encrypted(room) ? [] : [el("p", { className: "note" }, "🔓 Not encrypted")];
      root.append(list, status, ...warning, el("div", { className: "composer" }, input));
    },
    shown: () => {
      list.scrollTop = list.scrollHeight;
      input.focus();
    },
  };
  onChange = draw;
  draw();
  show(screen);
}

const session = savedSession();
if (session) void open(session);
else welcome();
