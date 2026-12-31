import "./boot-sw";
import {
  type MatrixClient,
  type MatrixEvent,
  MatrixEventEvent,
  NotificationCountType,
  type Room,
  RoomEvent,
} from "matrix-js-sdk";

import "./style.css";
import { bridgeOf, deliveries, encrypted, isBridged, nameOf, stateOf, textOf, writerOf } from "./chats.ts";
import { isVerified, login, logout, resolveServer, savedSession, type Session, start, takesPassword, unlock } from "./matrix";
import { answerCode, BEEPER_HOMESERVER, sendCode } from "./rules/beeper.ts";
import { effectiveServerInput, isBeeper, typedMxid } from "./rules/servers.ts";
import { dismiss, dismissAll, notificationState, notify, toggleNotifications } from "./notify.ts";
import { type Verification, verifyWithDevice } from "./verify.ts";
import { el, redraw, type Screen, show } from "./ui";

/** How many rows are drawn at once: an account on Beeper can have thousands of chats. */
const ROWS = 40;

let client: MatrixClient;
let onChange: (() => void) | undefined;
/** The chat on the screen, which notifies nothing while the app is in front. */
let reading: string | undefined;

function message(title: string, text: string): void {
  show({ title, render: (root) => root.append(el("p", { className: "note" }, text)) });
}

const reason = (error: unknown) => (error instanceof Error ? error.message : String(error));

// Sign in

function welcome(): void {
  onChange = reading = undefined;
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
  notify(client, { reading: () => reading, open: openRoom });
  // Coming back to the app reads what is on the screen.
  document.addEventListener("visibilitychange", () => !document.hidden && onChange?.());
  // A notification can have started the app, with its chat in the address.
  const wanted = /^#room=(.+)$/.exec(location.hash)?.[1];
  if (wanted) history.replaceState(null, "", location.pathname);
  if (!(await isVerified(client))) verify();
  else {
    chats();
    if (wanted) openRoom(decodeURIComponent(wanted));
  }
}

function openRoom(roomId: string): void {
  const room = client.getRoom(roomId);
  if (!room) return;
  dismiss(roomId);
  if (reading !== roomId) chat(room, ROWS, stateOf(client, room).archived);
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

/** Messages only: membership changes, reactions and edits don't get a line of their own. */
function messagesOf(room: Room): MatrixEvent[] {
  return room
    .getLiveTimeline()
    .getEvents()
    .filter(
      (event) =>
        ["m.room.message", "m.room.encrypted", "m.sticker"].includes(event.getType()) &&
        !event.isRelation("m.replace") &&
        !event.isRelation("m.annotation"),
    );
}

const unread = (room: Room) => room.getUnreadNotificationCount(NotificationCountType.Total) ?? 0;

function chats(focus?: string, limit = ROWS, archived = false): void {
  const screen: Screen = {
    title: archived ? "Archived" : "Chats",
    back: archived ? () => chats() : undefined,
    left: { label: "Options", run: () => options() },
    ok: { label: "Open", run: () => (document.activeElement as HTMLElement).click() },
    render: (root) => {
      const rooms = client
        .getVisibleRooms()
        .filter((room) => room.getMyMembership() === "join" && !room.isSpaceRoom())
        .map((room) => ({ room, state: stateOf(client, room) }))
        .filter(({ state }) => !state.hidden && state.archived === archived)
        .sort(
          (a, b) =>
            Number(b.state.pinned) - Number(a.state.pinned) ||
            b.room.getLastActiveTimestamp() - a.room.getLastActiveTimestamp(),
        );
      for (const { room, state } of rooms.slice(0, limit)) {
        const last = messagesOf(room).at(-1);
        const count = unread(room);
        const name = nameOf(client, room);
        const marks = [state.pinned && "📌", !encrypted(room) && "🔓"].filter(Boolean).join("");
        const about = [bridgeOf(room)?.name, last ? textOf(last, isBridged(room, last)) : ""].filter(Boolean).join(" · ");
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
  reading = undefined;
  show(screen);
  if (focus) document.querySelector<HTMLElement>(`[data-id="${CSS.escape(focus)}"]`)?.focus();
}

function notificationsLabel(): string {
  const state = notificationState();
  return state === "on" ? "Notifications: on" : state === "blocked" ? "Notifications: blocked" : "Notifications: off";
}

function options(focus = 0): void {
  onChange = reading = undefined;
  menu(
    "Options",
    [
      ["Archived chats", () => chats(undefined, ROWS, true)],
      [notificationsLabel(), () => void toggleNotifications().then(() => options(1))],
      ["Verify this phone", verify],
      ["Sign out", () => menu("Sign out?", [["Keep me signed in", () => chats()], ["Sign out", signOut]], () => chats())],
    ],
    () => chats(),
  );
  document.querySelectorAll<HTMLElement>("#screen .row")[focus]?.focus();
}

async function signOut(): Promise<void> {
  message("Samtal", "Signing out…");
  dismissAll();
  await logout(client);
  location.reload();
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
    const reports = deliveries(room);
    list.replaceChildren(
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
        node.append(el("small", {}, `${who ? `${who} · ` : ""}${time}${state}`));
        node.dataset.id = event.getId();
        return node;
      }),
    );
    if (focused) list.querySelector<HTMLElement>(`[data-id="${CSS.escape(focused)}"]`)?.focus();
    else if (atEnd) list.scrollTop = list.scrollHeight;
    const last = events.at(-1);
    if (!document.hidden) dismiss(room.roomId);
    if (last && !last.status && last.getId() !== read && !document.hidden) {
      read = last.getId()!;
      client.sendReadReceipt(last).catch(() => {});
    }
  };
  const back = () => chats(room.roomId, limit, archived);
  const screen: Screen = {
    title: nameOf(client, room),
    back,
    left: { label: "Older", run: older },
    ok: { label: "Send", run: send },
    right: { label: "Chats", run: back },
    render: (root) => {
      // E2E-2: what is not encrypted says so above the message box.
      const warning = encrypted(room) ? [] : [el("p", { className: "note" }, "🔓 Not encrypted")];
      root.append(list, status, ...warning, el("div", { className: "composer" }, input));
    },
  };
  onChange = draw;
  reading = room.roomId;
  show(screen);
  draw();
  list.scrollTop = list.scrollHeight;
  input.focus();
}

const session = savedSession();
if (session) void open(session);
else welcome();
