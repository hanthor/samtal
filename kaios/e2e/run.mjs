// The built app in Firefox 123 (the engine line of KaiOS 4), at the phone's screen size, against a real homeserver.
// The other people in the chats are matrix-js-sdk clients in this process, so what the app sends is read back by
// someone else. Needs `npm run build`, a homeserver with open registration (e2e/server.sh) and Playwright's Firefox.

import { createClient, MatrixEventEvent } from "matrix-js-sdk";
import { createCipheriv, createHash, hkdfSync, randomBytes } from "node:crypto";
import { mkdirSync, readFileSync } from "node:fs";
import { firefox } from "playwright-core";
import { runInNewContext } from "node:vm";
import { preview } from "vite";

import { decryptFile } from "../src/rules/files.ts";
import { media } from "./media.mjs";

const HOMESERVER = process.env.HOMESERVER ?? "http://127.0.0.1:8008";
// Where the built app is served; moved when something else has the port.
const APP_PORT = Number(process.env.APP_PORT ?? 4317);
const SHOTS = new URL("shots/", import.meta.url).pathname;
const PASSWORD = "throwaway-test-password";
const run = Date.now().toString(36);
// The SDK narrates every request; only the steps and failures are of interest here.
console.log = console.info = console.debug = console.trace = console.warn = () => {};

const say = (text) => process.stdout.write(`${text}\n`);
const step = (text) => say(`✓ ${text}`);
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const people = [];

async function person(name, displayName, keys = {}, username = `${name}-${run}`) {
  const account = await createClient({ baseUrl: HOMESERVER }).registerRequest({
    username,
    password: PASSWORD,
    auth: { type: "m.login.dummy" },
  });
  const client = createClient({
    baseUrl: HOMESERVER,
    userId: account.user_id,
    deviceId: account.device_id,
    accessToken: account.access_token,
    cryptoCallbacks: { getSecretStorageKey: async ({ keys: asked }) => [Object.keys(asked)[0], keys.key] },
  });
  people.push(client);
  await client.initRustCrypto({ useIndexedDB: false });
  await client.startClient();
  await new Promise((resolve) => client.once("sync", resolve));
  await client.setDisplayName(displayName);
  return { client, username, userId: account.user_id };
}

async function room(owner, guest, options) {
  const { room_id } = await owner.client.createRoom({ ...options, invite: [guest.userId] });
  await guest.client.joinRoom(room_id);
  await pause(1000);
  return room_id;
}

const encrypted = { type: "m.room.encryption", state_key: "", content: { algorithm: "m.megolm.v1.aes-sha2" } };

/** A chat of each kind that the inbox leaves out, and two that it keeps. */
async function seedKeptOut(alice, bob) {
  const mallory = await person("mallory", "Mallory");
  const make = async (name, options = {}, guest = bob) => {
    const id = await room(alice, guest, { name, ...options });
    await guest.client.sendTextMessage(id, `hello from ${name}`);
    return id;
  };
  const mark = (id, type, content) => alice.client.setRoomAccountData(id, type, content);
  const done = (id) => mark(id, "com.beeper.inbox.done", { at_ts: Date.now() + 500, updated_ts: Date.now() });

  // The order of the list: by the last message, whatever else has happened since.
  const pinned = await make("Pinned long ago");
  await alice.client.setRoomTag(pinned, "m.favourite", {});
  await pause(1100);
  const older = await make("Older talk");
  await pause(1100);
  await make("Newer talk");
  await pause(1100);
  const [talk] = (await alice.client.createMessagesRequest(older, null, 1, "b")).chunk;
  await bob.client.sendEvent(older, "m.reaction", { "m.relates_to": { rel_type: "m.annotation", event_id: talk.event_id, key: "👍" } });
  await alice.client.invite(older, mallory.userId);
  await mallory.client.joinRoom(older);
  await mallory.client.leave(older);
  // Enough that the message isn't among what the first sync brings.
  for (let i = 0; i < 4; i++) await alice.client.setRoomTopic(older, `topic ${i}`);

  const finished = await make("Done chat");
  const reacted = await make("Done, then a reaction");
  const revived = await make("Back again");
  await pause(1000);
  for (const id of [finished, reacted, revived]) await done(id);
  await pause(1500);
  // What happens in a chat without anyone writing: it stays done.
  const { event_id } = await alice.client.sendTextMessage(finished, "unused");
  await alice.client.redactEvent(finished, event_id);
  await done(finished);
  await pause(1000);
  await alice.client.setRoomTopic(finished, "a new topic");
  const [last] = (await alice.client.createMessagesRequest(reacted, null, 1, "b")).chunk;
  await bob.client.sendEvent(reacted, "m.reaction", { "m.relates_to": { rel_type: "m.annotation", event_id: last.event_id, key: "👍" } });
  await bob.client.sendTextMessage(revived, "one more thing");

  const trashed = await make("Trashed chat");
  await alice.client.setAccountData("dev.send.trash", { rooms: { [trashed]: { trashed_at: Date.now(), was_muted: false } } });
  const hidden = await make("Hidden by label");
  await alice.client.setRoomTag(hidden, "u.hidden", {});
  await alice.client.setAccountData("dev.send.labels", { labels: { "u.hidden": { hidden: true } } });
  const snoozed = await make("Snoozed chat");
  await alice.client.setAccountData("dev.send.chats", {
    rooms: { [snoozed]: { hidden_until: Date.now() + 3_600_000, hidden_after: Date.now() + 60_000 } },
  });
  const blocked = await make("Blocked chat", { is_direct: true }, mallory);
  await alice.client.setAccountData("m.direct", { [mallory.userId]: [blocked] });
  await alice.client.setIgnoredUsers([mallory.userId]);
  await make("A space", { creation_content: { type: "m.space" } });

  const before = await make("Old home");
  const after = await make("Moved here", { creation_content: { predecessor: { room_id: before, event_id: "$gone" } } });
  await alice.client.sendStateEvent(before, "m.room.tombstone", { body: "moved", replacement_room: after }, "");
  return { finished, older };
}

/** Waits until `client` has an event of the room that `test` accepts. */
async function got(client, roomId, test, what) {
  for (let i = 0; i < 150; i++) {
    const events = client.getRoom(roomId)?.getLiveTimeline().getEvents() ?? [];
    for (const event of events) await client.decryptEventIfNeeded(event);
    const found = events.find(test);
    if (found) return found;
    await pause(200);
  }
  throw new Error(`The other client never got ${what}`);
}

/** Whether the event was taken back: as the SDK sees it, or by the redaction itself, which is all Spindle gives it. */
const takenBack = (client, roomId, id, what) =>
  got(client, roomId, (e) => (e.getId() === id && e.isRedacted()) || (e.getType() === "m.room.redaction" && e.getContent().redacts === id), what);

const labels = async (page) => (await page.locator("#screen .row b").allInnerTexts()).map((row) => row.replace(/^\d+\s+/, ""));

/** "Older messages" is the last row of what the left key adds, while nothing else has the focus. */
async function olderByKeys(page, phone, press) {
  await phone("SoftLeft");
  await page.locator("#screen .row", { hasText: "Older messages" }).waitFor();
  await press(String((await page.locator("#screen .row").count())));
}

/** MSG-1 and MSG-4: react, reply, edit, copy, forward and delete, with the keys alone. */
async function messageActions({ page, alice, bob, older, press, see, title, message, shot }) {
  const roomId = await room(bob, alice, { name: "Action room", initial_state: [encrypted] });
  const { event_id: asked } = await bob.client.sendTextMessage(roomId, "Lunch at noon?");
  await page.getByText("Lunch at noon?").click();
  await title("Action room");
  const theirs = message("Lunch at noon?").first();
  const on = async (bubble) => {
    await bubble.focus();
    await page.locator("#sk-left", { hasText: "Actions" }).waitFor();
    await press("Enter");
    await title("Message");
  };
  const choose = async (label) => {
    const rows = await labels(page);
    if (!rows.includes(label)) throw new Error(`No ${label} among ${rows}`);
    await press(String(rows.indexOf(label) + 1));
  };

  await on(theirs);
  if ((await labels(page)).join() !== "React,Reply,Copy text,Forward,Details") throw new Error(`Offered ${await labels(page)}`);
  await shot("actions");
  await choose("React");
  await page.locator("#screen .cell").first().waitFor();
  await shot("picker");
  await press("1");
  await title("Action room");
  const mine = await got(bob.client, roomId, (e) => e.getType() === "m.reaction" && e.getSender() === alice.userId, "the reaction");
  if (mine.getContent()["m.relates_to"].key !== "👍") throw new Error("Another emoji than the one chosen");
  await bob.client.sendEvent(roomId, "m.reaction", { "m.relates_to": { rel_type: "m.annotation", event_id: asked, key: "👍" } });
  await theirs.locator(".reactions span.on", { hasText: "👍 2" }).waitFor();
  await shot("reactions");
  await on(theirs);
  await choose("React");
  // Arrows move over the grid, and OK takes what has the focus: one's own, which takes it back.
  await press("ArrowRight");
  await press("ArrowLeft");
  await press("Enter");
  await theirs.locator(".reactions span:not(.on)", { hasText: "👍 1" }).waitFor();
  await takenBack(bob.client, roomId, mine.getId(), "the reaction taken back");
  step("a reaction is added with a number key, counted with others', and taken back");

  await on(theirs);
  await choose("Reply");
  await see("↩ Bob Berg: Lunch at noon?");
  await shot("replying");
  await page.keyboard.type("Yes, see you");
  await press("Enter");
  const answer = await got(bob.client, roomId, (e) => e.getContent().body === "Yes, see you", "the reply");
  if (answer.replyEventId !== asked || !answer.isEncrypted()) throw new Error("The reply doesn't answer the message, or isn't encrypted");
  await message("Yes, see you").locator(".quote", { hasText: "Bob Berg: Lunch at noon?" }).waitFor();
  step("a reply quotes the message, and arrives encrypted as a reply to it");

  const draft = page.getByLabel("Message");
  await draft.fill("not yet sent");
  await on(message("Yes, see you"));
  await choose("Edit");
  if ((await draft.inputValue()) !== "Yes, see you") throw new Error(`Editing started from ${await draft.inputValue()}`);
  await draft.fill("Yes, see you at one");
  await press("Enter");
  await got(bob.client, roomId, (e) => e.getId() === answer.getId() && e.getContent().body === "Yes, see you at one", "the edit");
  const edited = message("Yes, see you at one");
  await edited.locator("small", { hasText: "edited" }).waitFor();
  await edited.locator(".quote").waitFor();
  if ((await draft.inputValue()) !== "not yet sent") throw new Error("Editing lost the draft");
  await draft.fill("");
  step("an own message is edited, and the draft comes back");

  await on(edited);
  await choose("Reply");
  await page.locator("#sk-left", { hasText: "Cancel" }).waitFor();
  await press("Backspace");
  await page.locator(".note.about", { hasText: "↩" }).waitFor({ state: "hidden" });
  await title("Action room");
  await on(edited);
  await choose("Copy text");
  await see("Copied");
  await on(edited);
  await choose("Details");
  await see("End-to-end encrypted");
  await shot("details");
  await press("Backspace");
  await press("Backspace");
  await title("Action room");
  step("Back leaves a reply before the chat; text is copied, and details show");

  await on(edited);
  await choose("Forward");
  await page.locator("#screen .row", { hasText: "Older talk" }).focus();
  await press("Enter");
  // The chat it goes to isn't encrypted: it says so first, and doesn't send by itself.
  await see("Choose another chat");
  await choose("Forward anyway");
  await got(bob.client, older, (e) => e.getContent().body === "Yes, see you at one" && !e.replyEventId, "the forwarded message");
  await see("Forwarded to Older talk");
  step("a message is forwarded to another chat, without what it replied to");

  await on(edited);
  await choose("Delete");
  await see("Delete for everyone");
  await shot("delete");
  // The first choice keeps it.
  await press("Enter");
  await title("Message");
  await choose("Delete");
  await press("2");
  await message("Message deleted").waitFor();
  await takenBack(bob.client, roomId, answer.getId(), "the deletion");
  step("an own message is deleted for everyone, after asking");
  await draft.focus();
  await press("Backspace");
  await title(/^Chats$/);
}

/** Only the recent chats are made into rooms at a launch (src/window.ts); the rest when something needs them. */
async function windowed({ page, alice, bob, press, phone, see, title, message, shot }) {
  const make = async (name, initial_state = []) => {
    const { room_id: id } = await bob.client.createRoom({ name, invite: [alice.userId], initial_state });
    await alice.client.joinRoom(id);
    await bob.client.sendTextMessage(id, `news of ${name}`);
    return id;
  };
  // Oldest first: three that will be far down the list, then enough to fill the window and more, and newest of all
  // ones that the inbox leaves out, which must not use the window up.
  const harbour = await make("Ancient harbour", [encrypted]);
  const lantern = await make("Ancient lantern", [encrypted]);
  const meadow = await make("Ancient meadow", [encrypted]);
  await pause(1100);
  for (let i = 0; i < 20; i++) await make(`Filler ${i}`);
  let last;
  for (let i = 0; i < 12; i++) {
    const id = (last = await make(`${i % 2 ? "Shelved" : "Secret"} ${i}`));
    await alice.client.setRoomTag(id, i % 2 ? "m.lowpriority" : "u.hidden", {});
  }
  await page.evaluate(() => localStorage.setItem("samtal.window", "8"));
  // The SDK writes what it has at a launch and then every five minutes: launches until the new chats are in it.
  const saved = () =>
    page.evaluate(
      (id) =>
        new Promise((resolve) => {
          const open = indexedDB.open("matrix-js-sdk:samtal");
          open.onsuccess = () => {
            const all = open.result.transaction("sync").objectStore("sync").getAll();
            all.onsuccess = () => (open.result.close(), resolve(all.result.some((one) => id in (one.roomsData?.join ?? {}))));
          };
        }),
      last,
    );
  for (let i = 0; i < 5 && !(await saved()); i++) {
    await page.reload();
    await title(/^Chats$/);
    await pause(5000);
  }
  if (!(await saved())) throw new Error("The new chats were never saved");
  await page.reload();
  await title(/^Chats$/);
  await page.locator(".row", { hasText: "More chats…" }).waitFor();
  await pause(2000);
  const names = () => labels(page);
  let rows = await names();
  if (rows.some((row) => /Ancient|Secret|Shelved|Filler 0$/.test(row))) throw new Error(`The window lists ${rows}`);
  if (rows.filter((row) => row.includes("Filler")).length < 7) throw new Error(`The window is filtered away: ${rows}`);
  await shot("window");
  step("a launch lists the recent chats only, and what the inbox leaves out doesn't use up the window");

  const find = async (text) => {
    await phone("SoftLeft");
    await page.getByText("Find a chat").click();
    await title("Find a chat");
    await page.getByLabel("Name of a chat").fill(text);
    await pause(500);
    return names();
  };
  if ((await find("ancient")).length !== 3) throw new Error(`Found ${await names()}`);
  await shot("find");
  await phone("SoftLeft");
  await title(/^Chats$/);
  if ((await find("secret")).length) throw new Error(`Found hidden chats: ${await names()}`);
  await page.getByLabel("Name of a chat").fill("shelved 1");
  await page.locator(".row", { hasText: "Shelved 11" }).locator("span", { hasText: "Archived" }).waitFor();
  await page.getByLabel("Name of a chat").fill("HARBÓUR");
  await page.locator(".row", { hasText: "Ancient harbour" }).waitFor();
  await page.getByLabel("Name of a chat").focus();
  await press("Enter");
  await title("Ancient harbour");
  await message("news of Ancient harbour").waitFor();
  await page.getByLabel("Message").fill("from far down the list");
  await press("Enter");
  await got(bob.client, harbour, (e) => e.getContent().body === "from far down the list" && e.isEncrypted(), "the message to an old chat");
  await page.getByLabel("Message").focus();
  await press("Backspace");
  await title("Find a chat");
  step("search finds a chat that wasn't loaded by its name, and it is read and written in, encrypted");

  await phone("SoftLeft");
  await title(/^Chats$/);
  await bob.client.sendTextMessage(lantern, "a lamp is lit");
  const lit = page.locator("#screen .row", { hasText: "a lamp is lit" });
  await lit.locator("b", { hasText: "Ancient lantern (2)" }).waitFor();
  await lit.click();
  await message("a lamp is lit").waitFor();
  await message("news of Ancient lantern").waitFor();
  await page.getByLabel("Message").focus();
  await press("Backspace");
  step("a message in a chat that wasn't loaded brings it to the top, unread and decrypted, with its history");

  const before = (await names()).length;
  await page.locator(".row", { hasText: "More chats…" }).focus();
  await page.waitForFunction((count) => document.querySelectorAll("#screen .row").length > count, before);
  for (let i = 0; i < 8 && !(await page.locator(".row", { hasText: "Ancient meadow" }).count()); i++) {
    await page.locator(".row", { hasText: "More chats…" }).focus().catch(() => {});
    await pause(1000);
  }
  rows = await names();
  const filler = (i) => rows.findIndex((row) => new RegExp(`Filler ${i}\\b`).test(row));
  if (!(filler(19) < filler(10) && filler(10) < filler(0))) throw new Error(`Out of order: ${rows}`);
  if (rows.some((row) => /Secret|Shelved/.test(row))) throw new Error(`Lengthening listed ${rows}`);
  step("scrolling to the end of the list lengthens it, in order");

  await phone("SoftLeft");
  await page.getByText("Archived chats").click();
  await page.locator(".row", { hasText: "Shelved 11" }).waitFor();
  await press("Backspace");
  step("the archive has its own recent chats");

  // A message that couldn't be sent waits in a chat that the next launch doesn't load.
  await page.route("**/rooms/*/send/**", (route) => route.abort());
  await find("meadow");
  await page.locator(".row", { hasText: "Ancient meadow" }).click();
  await title("Ancient meadow");
  await page.getByLabel("Message").fill("waiting far down");
  await press("Enter");
  await message("waiting far down").waitFor();
  await pause(2000);
  await page.reload();
  await title(/^Chats/);
  await page.unroute("**/rooms/*/send/**");
  await got(bob.client, meadow, (e) => e.getContent().body === "waiting far down" && e.isEncrypted(), "the message left waiting");
  step("a message waiting in a chat that wasn't loaded is sent after a restart");
  await page.evaluate(() => localStorage.removeItem("samtal.window"));
  await page.reload();
  await title(/^Chats$/);
}

/** What the Android app uploads (ContactNames.kt), made here from the account's backup key. */
async function sealedNames(client, names) {
  const backup = await client.getCrypto().getSessionBackupPrivateKey();
  const key = new Uint8Array(hkdfSync("sha256", backup, new Uint8Array(32), "dev.send.contact_names.v1", 32));
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  cipher.setAAD(Buffer.from(`dev.send.contact_names|1|${client.getUserId()}`));
  const data = Buffer.concat([cipher.update(JSON.stringify({ names })), cipher.final(), cipher.getAuthTag()]);
  return { v: 1, iv: iv.toString("base64").replace(/=+$/, ""), ciphertext: data.toString("base64").replace(/=+$/, "") };
}

/** BRG-5 and BRG-10: an iMessage chat goes by the contact's name, and offers only what its network can do. */
async function contactNames({ page, alice, press, see, title, message, shot }) {
  const number = `1202${String(Date.now()).slice(-7)}`;
  const them = await person("imessage", `+${number}`, {}, `sh-imessage_${number}`);
  const bot = await person("imessagebot", "iMessage bridge bot");
  const features = { reply: -1, edit: -1, delete: -1, reaction: 2, allowed_reactions: ["❤️", "👍"] };
  const { room_id: roomId } = await bot.client.createRoom({
    invite: [alice.userId, them.userId],
    initial_state: [
      { type: "m.bridge", state_key: "test", content: { protocol: { id: "imessage" }, bridgebot: bot.userId, "com.beeper.room_type": "dm" } },
      { type: "com.beeper.room_features", state_key: "test", content: features },
    ],
  });
  await them.client.joinRoom(roomId);
  await alice.client.joinRoom(roomId);
  await pause(1000);
  await them.client.sendTextMessage(roomId, "On my way");
  const row = page.locator("#screen .row", { hasText: "On my way" });
  await row.locator("b", { hasText: `+${number}` }).waitFor();

  await alice.client.setAccountData("dev.send.contact_names", await sealedNames(alice.client, { [`+${number}`]: "Maya Chen" }));
  await row.locator("b", { hasText: "Maya Chen" }).waitFor();
  await shot("contact-name");
  await row.click();
  await title("Maya Chen");
  await message("On my way").locator("small", { hasText: "Maya Chen" }).waitFor();
  step("the names the Android app uploaded, encrypted, show in place of numbers");

  await message("On my way").focus();
  await press("Enter");
  if ((await labels(page)).join() !== "React,Copy text,Forward,Details") throw new Error(`Offered ${await labels(page)}`);
  await press("1");
  await page.locator("#screen .cell").first().waitFor();
  const cells = (await page.locator("#screen .cell").allInnerTexts()).map((cell) => cell.replace(/[\s\d]/g, ""));
  if (cells.join() !== "👍,❤️") throw new Error(`The picker has ${cells}`);
  await press("2");
  await message("On my way").locator(".reactions span.on", { hasText: "❤️ 1" }).waitFor();
  step("a network's room features hide what it can't do, and limit the reactions");
  await page.getByLabel("Message").focus();
  await press("Backspace");
  await title(/^Chats$/);

  await alice.client.setAccountData("dev.send.contact_names", {});
  await row.locator("b", { hasText: `+${number}` }).waitFor();
  step("when sharing is turned off, the numbers are back");
}

/** An account with a recovery key, an encrypted chat, a group with history, a bridged chat and an archived one. */
async function seed() {
  const keys = {};
  const alice = await person("alice", "Alice", keys);
  const bob = await person("bob", "Bob Berg");
  const bot = await person("whatsappbot", "WhatsApp bridge bot");

  const crypto = alice.client.getCrypto();
  const recovery = await crypto.createRecoveryKeyFromPassphrase();
  keys.key = recovery.privateKey;
  await crypto.bootstrapCrossSigning({
    authUploadDeviceSigningKeys: (upload) =>
      upload({ type: "m.login.password", identifier: { type: "m.id.user", user: alice.username }, password: PASSWORD }),
  });
  await crypto.bootstrapSecretStorage({
    createSecretStorageKey: async () => recovery,
    setupNewSecretStorage: true,
    setupNewKeyBackup: true,
  });

  const chat = await room(bob, alice, { name: "Bob Berg", initial_state: [encrypted] });
  const group = await room(alice, bob, { name: "Hiking group", initial_state: [encrypted] });
  const old = await room(alice, bob, { name: "Old project", initial_state: [encrypted] });
  await alice.client.setRoomTag(old, "m.lowpriority", {});
  for (let i = 1; i <= 25; i++) await bob.client.sendTextMessage(group, `walk ${i}`);
  for (const body of ["Are we still on for Saturday?", "I can bring the coffee"]) await bob.client.sendTextMessage(chat, body);

  // A room as a bridge would leave it: its state event, and the bot's report that the message arrived.
  const { room_id: bridged } = await bot.client.createRoom({
    invite: [alice.userId, bob.userId],
    initial_state: [
      {
        type: "m.bridge",
        state_key: "test",
        content: { protocol: { id: "whatsapp" }, bridgebot: bot.userId, "com.beeper.room_type": "dm" },
      },
    ],
  });
  await bob.client.joinRoom(bridged);
  await alice.client.joinRoom(bridged);
  await pause(1000);
  await bob.client.sendTextMessage(bridged, "Hello from WhatsApp");
  const { event_id } = await alice.client.sendTextMessage(bridged, "Got it");
  await bot.client.sendEvent(bridged, "com.beeper.message_send_status", {
    status: "SUCCESS",
    delivered_to_users: [bob.userId],
    "m.relates_to": { event_id },
  });
  const { finished, older } = await seedKeptOut(alice, bob);
  // Time for the room keys to reach the backup.
  await pause(4000);
  return { alice, bob, chat, group, finished, older, recovery: recovery.encodedPrivateKey };
}

/**
 * The service worker's side of a tap on a notification, which only the installed app runs: it is loaded into a
 * stand-in for the worker, with and without a window already open.
 */
async function tapNotification() {
  const listeners = {};
  const did = [];
  let windows = [];
  runInNewContext(readFileSync(new URL("../public/sw.js", import.meta.url), "utf8"), {
    self: {
      addEventListener: (type, listener) => (listeners[type] = listener),
      clients: { matchAll: async () => windows, openWindow: async (url) => did.push(["open", url]) },
    },
  });
  const tap = async () => {
    let work;
    listeners.notificationclick({
      notification: { data: { room: "!a:x" }, close: () => did.push(["close"]) },
      waitUntil: (promise) => (work = promise),
    });
    await work;
  };
  await tap();
  windows = [{ postMessage: (m) => did.push(["post", m.open]), focus: async () => did.push(["focus"]) }];
  await tap();
  const expected = [["close"], ["open", "/index.html#room=!a%3Ax"], ["close"], ["post", "!a:x"], ["focus"]];
  if (JSON.stringify(did) !== JSON.stringify(expected)) throw new Error(`A tap did ${JSON.stringify(did)}`);
  step("a tapped notification brings the app forward on its chat, or opens it there");
}

/** Every string kept by the app outside the SDK's own stores, as someone reading its files would find it. */
const inTheClear = (page) =>
  page.evaluate(async () => {
    const found = [JSON.stringify(localStorage)];
    for (const name of await caches.keys()) {
      const cache = await caches.open(name);
      for (const request of await cache.keys()) found.push(await (await cache.match(request)).text());
    }
    const done = (request) => new Promise((resolve, reject) => ((request.onsuccess = () => resolve(request.result)), (request.onerror = reject)));
    const db = await done(indexedDB.open("samtal.instant"));
    const key = await done(db.transaction("keys").objectStore("keys").get("key"));
    if (!key || key.extractable) found.push("THE KEY CAN BE READ OUT");
    const names = db.transaction("sealed").objectStore("sealed");
    for (const one of await done(names.getAll())) found.push(new TextDecoder().decode(one.data));
    db.close();
    return found.join("\n");
  });

/** Restarts: what can be read and written before the account has loaded, and what becomes of what was written. */
async function restarts({ page, alice, bob, chat, group, archived, gone, listed, press, phone, see, title, message, shot, hide, reply }) {
  /** The messages of a chat with this text, as the other person has them. */
  const copies = (roomId, body) =>
    (bob.client.getRoom(roomId)?.getLiveTimeline().getEvents() ?? []).filter((e) => e.getContent().body === body);
  // Putting the app away saves at once.
  await hide(true);
  await pause(2500);
  await hide(false);

  // The app's own code is held back: what is on the screen is the first bundle's.
  let held;
  let release = () => {};
  const hold = () => (held = new Promise((resolve) => (release = resolve)));
  await page.route("**/assets/main-*.js", async (route) => {
    await held;
    // A reload has given up on the ones it left behind.
    await route.continue().catch(() => {});
  });
  hold();
  await page.reload();
  await title("Chats · updating");
  await see("coffee").catch(() => {});
  await listed(["Bob Berg", "Hiking group"], [...archived, ...gone]);
  const kept = await inTheClear(page);
  for (const secret of [reply, "coffee", "Hiking group", "walk 25", "THE KEY CAN BE READ OUT"]) {
    if (kept.includes(secret)) throw new Error(`Found in the clear: ${secret}`);
  }
  step("the saved chats are on the first screen, and nothing of them is kept readable");
  await shot("updating");
  await page.locator(".row", { hasText: "Hiking group" }).focus();
  await press("Enter");
  await title("Hiking group");
  await message("walk 25").waitFor();
  const draft = page.getByLabel("Message");
  await page.keyboard.type("Written before loading");
  await press("Enter");
  await message("Written before loading").locator("small", { hasText: "waiting to send" }).waitFor();
  await page.keyboard.type("Never mind this");
  await press("Enter");
  await message("Never mind this").focus();
  await page.locator("#sk-ok", { hasText: "Cancel send" }).waitFor();
  await press("Enter");
  await message("Never mind this").waitFor({ state: "detached" });
  await shot("queued");
  step("a saved chat is read and written in before the app has loaded, and a waiting message is cancelled");

  await page.reload();
  await title("Chats · updating");
  await see("✎ 1 waiting to send");
  await page.locator(".row", { hasText: "Hiking group" }).focus();
  await press("Enter");
  await message("Written before loading").waitFor();
  await page.keyboard.type("half typed");
  release();
  await got(bob.client, group, (e) => e.getContent().body === "Written before loading" && e.isEncrypted(), "the queued message");
  await message("Written before loading").locator("small", { hasText: "waiting" }).waitFor({ state: "detached" });
  if ((await draft.inputValue()) !== "half typed") throw new Error(`Loading left ${await draft.inputValue()} typed`);
  await title("Hiking group");
  await pause(3000);
  const times = copies(group, "Written before loading").length;
  if (times !== 1 || copies(group, "Never mind this").length) throw new Error(`Sent ${times} times, or what was cancelled`);
  step("it outlives a restart, is sent once and encrypted when the account has loaded, and what was typed stays");

  // The server takes a message, and the app is gone before it hears so.
  await draft.fill("");
  let taken;
  const arrived = new Promise((resolve) => (taken = resolve));
  await page.route("**/rooms/*/send/**", async (route) => {
    await route.fetch();
    taken();
  });
  await draft.fill("Only once");
  await press("Enter");
  await arrived;
  await page.reload();
  await page.unroute("**/rooms/*/send/**");
  await title(/^Chats$/);
  await got(bob.client, group, (e) => e.getContent().body === "Only once", "the interrupted message");
  await pause(5000);
  if (copies(group, "Only once").length !== 1) throw new Error(`An interrupted send arrived ${copies(group, "Only once").length} times`);
  await page.getByText("Hiking group").click();
  await message("Only once").waitFor();
  if ((await message("Only once").count()) !== 1) throw new Error("The message shows twice");
  step("a send that a restart interrupted arrives once");
  await phone("GoBack");

  // What arrives while the app is closed is on the first screen, before the app has loaded.
  await page.goto(new URL("icon-56.png", page.url()).href);
  const rooms = bob.client.getRooms().filter((r) => !r.hasEncryptionStateEvent() && r.findEventById);
  const bridged = rooms.find((r) => r.getLiveTimeline().getEvents().some((e) => e.getContent().body === "Hello from WhatsApp"));
  await bob.client.sendTextMessage(bridged.roomId, "Sent while you were away");
  await bob.client.sendTextMessage(chat, "Secret while you were away");
  hold();
  await page.goto(new URL("index.html", page.url()).href);
  await title("Chats · updating");
  await see("WhatsApp · Sent while you were away");
  await page.getByText("New message, opening…").first().waitFor();
  await page.locator(".row", { hasText: "WhatsApp" }).focus();
  await press("Enter");
  await message("Sent while you were away").waitFor();
  await page.keyboard.type("Answered in the clear");
  await press("Enter");
  release();
  await got(bob.client, bridged.roomId, (e) => e.getContent().body === "Answered in the clear" && !e.isEncrypted(), "the unencrypted queued message");
  await message("Answered in the clear").locator("small", { hasText: "waiting" }).waitFor({ state: "detached" });
  await phone("GoBack");
  await see("Secret while you were away");
  step("what arrived meanwhile is asked for at once: readable where it isn't encrypted, and then the rest");

  // KaiOS: a Back that the app doesn't take goes to the home screen and leaves it running; End closes it unless
  // the press is taken.
  await title(/^Chats$/);
  await page.evaluate(() => Object.defineProperty(navigator, "b2g", { value: {}, configurable: true }));

  const prevented = (key, type = "keydown") =>
    page.evaluate(
      ([key, type]) => !document.activeElement.dispatchEvent(new KeyboardEvent(type, { key, bubbles: true, cancelable: true })),
      [key, type],
    );
  await phone("SoftLeft");
  await page.getByText("Close Samtal").waitFor();
  await phone("GoBack");
  await page.locator(".row", { hasText: "Hiking group" }).waitFor();
  if (!(await prevented("Backspace"))) throw new Error("A second Back at once would leave the app");
  await pause(700);
  if (await prevented("Backspace")) throw new Error("Back on the chat list was kept from the system");
  await title(/^Chats$/);
  if (!(await prevented("EndCall"))) throw new Error("The first End would close the app");
  await title("Press End again to close");
  if (!(await prevented("EndCall", "keyup"))) throw new Error("The release of End was left to the system");
  if (await prevented("EndCall")) throw new Error("A second End didn't close the app");
  await pause(3200);
  if (!(await prevented("EndCall"))) throw new Error("A late second End closed the app");
  await prevented("EndCall", "keyup");
  await page.evaluate(() => delete navigator.b2g);
  step("on KaiOS, Back on the chat list leaves the app running, and End has to be pressed twice");
}

/** A file as another client sends it into an encrypted room; `spoiled` names a hash that isn't its own. */
async function attach(sender, roomId, content, plain, spoiled = false) {
  const key = randomBytes(32);
  const iv = Buffer.concat([randomBytes(8), Buffer.alloc(8)]);
  const data = createCipheriv("aes-256-ctr", key, iv).update(plain);
  const { content_uri } = await sender.client.uploadContent(data, { type: "application/octet-stream" });
  const bare = (bytes) => bytes.toString("base64").replace(/=+$/, "");
  const file = {
    v: "v2",
    url: content_uri,
    key: { kty: "oct", alg: "A256CTR", k: key.toString("base64url"), ext: true, key_ops: ["encrypt", "decrypt"] },
    iv: bare(iv),
    hashes: { sha256: bare(createHash("sha256").update(spoiled ? "something else" : data).digest()) },
  };
  await sender.client.sendMessage(roomId, { ...content, file });
}

/** BRG-9: the files that the Android app's tests take from the bridges' own code. */
async function beeperFiles() {
  const samples = JSON.parse(readFileSync(new URL("../../app/src/test/resources/floe.json", import.meta.url), "utf8"));
  const file = (sample, hash) => ({
    v: "com.beeper.floe.v1",
    floe_key: sample.key,
    floe_header: sample.header,
    ...(hash && { hashes: { sha256: hash } }),
  });
  const bytes = (sample) => new Uint8Array(Buffer.from(sample.data, "base64"));
  for (const sample of samples) {
    const expected = Buffer.from(Array.from({ length: sample.size }, (_, i) => (i * 7) % 251));
    for (const hash of [undefined, sample.sha256]) {
      if (!expected.equals(await decryptFile(bytes(sample), file(sample, hash)))) throw new Error(`A ${sample.size} byte file differs`);
    }
  }
  const last = samples.at(-1);
  const flipped = bytes(last);
  flipped[flipped.length - 1] ^= 1;
  for (const [data, hash] of [[flipped], [bytes(last).subarray(0, 8192)], [bytes(last), samples[0].sha256]]) {
    const opened = await decryptFile(data, file(last, hash)).then(() => true, () => false);
    if (opened) throw new Error("A spoiled file opened");
  }
  step("the files of Beeper's bridges open, and spoiled ones don't");
}

/** A session that the server ended, and a server that can't be reached when there is nothing saved to show. */
async function endings({ page, alice, press, phone, see, title, shot }) {
  const signIn = async () => {
    await page.getByText("Matrix account").click();
    await page.getByLabel("Server", { exact: true }).fill(HOMESERVER);
    await page.getByLabel("Username or @user:server").fill(alice.username);
    await page.getByLabel("Password").fill(PASSWORD);
    await press("Enter");
  };
  const revoke = async () => {
    const token = await page.evaluate(() => JSON.parse(localStorage.getItem("samtal.session")).accessToken);
    const answer = await fetch(`${HOMESERVER}/_matrix/client/v3/logout`, { method: "POST", headers: { authorization: `Bearer ${token}` } });
    if (!answer.ok) throw new Error("The session could not be ended");
  };
  const unreachable = () => page.route("**/sync?*", (route) => route.abort());
  const reachable = () => page.unroute("**/sync?*");

  await signIn();
  await page.getByText("Skip for now").click();
  await see("Hiking group");
  await revoke();
  await title("Signed out");
  await page.reload();
  await title("Signed out");
  await shot("signed-out");
  step("a session ended elsewhere says so, at once and after a restart");
  await press("Enter");
  await see("Matrix account");

  await unreachable();
  await signIn();
  await title("Can't reach the server");
  await shot("unreachable");
  await reachable();
  await title("Verify this phone");
  step("a first sync that fails says so, and goes on when the server answers");
  await page.getByText("Skip for now").click();
  await see("Hiking group");
  await phone("SoftLeft");
  await page.getByText("Sign out").click();
  await page.getByText("Sign out", { exact: true }).last().click();
  await see("Matrix account");

  await unreachable();
  await signIn();
  await title("Can't reach the server");
  await revoke();
  await reachable();
  await page.reload();
  await title("Signed out");
  await press("Enter");
  await see("Matrix account");
  step("an ended session with nothing saved doesn't hang, and its keys don't stand in a new sign-in's way");
}

async function main() {
  mkdirSync(SHOTS, { recursive: true });
  await tapNotification();
  await beeperFiles();
  const { alice, bob, chat, group, finished, older, recovery } = await seed();
  const reply = "Sent from the flip phone";
  const received = new Promise((resolve) => {
    bob.client.on(MatrixEventEvent.Decrypted, (event) => {
      if (event.getRoomId() === chat && event.getSender() === alice.userId && event.getContent().body === reply) {
        resolve(event.isEncrypted());
      }
    });
  });

  const server = await preview({ root: new URL("..", import.meta.url).pathname, preview: { host: "127.0.0.1", port: APP_PORT, strictPort: true } });
  // A made-up microphone, allowed without asking.
  const browser = await firefox.launch({
    firefoxUserPrefs: { "media.navigator.streams.fake": true, "media.navigator.permission.disabled": true },
  });
  const page = await browser.newPage({ viewport: { width: 240, height: 320 }, deviceScaleFactor: 2 });
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  // Headless Firefox shows no notifications, so they are written down instead.
  await page.addInitScript(() => {
    // Beeper's done markers count only on Beeper; this server is told to pass for it.
    localStorage.setItem("samtal.test.beeper", "1");
    window.notes = [];
    window.Notification = class {
      static permission = "granted";
      static requestPermission = async () => "granted";
      constructor(title, { body, tag }) {
        Object.assign(this, { title, body, tag, closed: false });
        window.notes.push(this);
      }
      close() {
        this.closed = true;
      }
    };
  });
  const notes = () => page.evaluate(() => window.notes.map(({ title, body, tag, closed }) => ({ title, body, tag, closed })));
  const noted = (body) => page.waitForFunction((b) => window.notes.some((n) => n.body === b), body);
  const hide = (hidden) =>
    page.evaluate((value) => {
      Object.defineProperty(document, "hidden", { value, configurable: true });
      document.dispatchEvent(new Event("visibilitychange"));
    }, hidden);
  const shot = (name) => page.screenshot({ path: `${SHOTS}${name}.png` });
  const press = async (key) => {
    await page.keyboard.press(key);
    await page.waitForTimeout(400);
  };
  // The phone's own key names, which Playwright has no physical key for.
  const phone = async (key) => {
    await page.evaluate(
      (k) => document.activeElement.dispatchEvent(new KeyboardEvent("keydown", { key: k, bubbles: true, cancelable: true })),
      key,
    );
    await page.waitForTimeout(400);
  };
  const see = (text, options) => page.getByText(text, options).waitFor();
  const title = (text) => page.locator("#title", { hasText: text }).waitFor();
  const message = (text) => page.locator(".msg", { hasText: text });

  try {
    page.setDefaultTimeout(60_000);
    say(`Firefox ${browser.version()}`);
    await page.goto(`http://127.0.0.1:${APP_PORT}/`);
    await see("Matrix account");
    await press("ArrowDown");
    await press("Enter");
    await page.getByLabel("Server", { exact: true }).fill(HOMESERVER);
    await press("ArrowDown");
    await page.keyboard.type(alice.username);
    await press("ArrowDown");
    await page.keyboard.type("wrong-password");
    // The server's own refusal, not just any error on the screen.
    const refused = page.waitForResponse((r) => r.url().endsWith("/login") && r.request().method() === "POST");
    await phone("MicrophoneToggle");
    if ((await refused).status() !== 403) throw new Error("The wrong password was not refused");
    await page.locator(".note.error").waitFor();
    step("a wrong password is refused");
    await page.getByLabel("Password").fill(PASSWORD);
    await page.getByLabel("Password").focus();
    await phone("MicrophoneToggle");
    await page.getByText("Type the recovery key").click();
    await page.getByLabel("Recovery key or passphrase").fill("not the key");
    await press("Enter");
    await see("That recovery key is not the right one.");
    step("a wrong recovery key is refused");
    await page.getByLabel("Recovery key or passphrase").fill(recovery);
    await press("Enter");
    await see("WhatsApp · Got it");
    await see("coffee");
    await shot("chats");
    step("signed in, and the other person's messages are decrypted");
    const names = async () => (await page.locator("#screen .row b").allInnerTexts()).map((t) => t.replace(/^[📌🔓 ]+| \(\d+\)$/gu, ""));
    const listed = async (here, not) => {
      const all = await names();
      const missing = here.filter((name) => !all.includes(name));
      const extra = not.filter((name) => all.includes(name));
      if (missing.length || extra.length) throw new Error(`Listed ${all}; missing ${missing}; not wanted ${extra}`);
    };
    const archived = ["Old project", "Done chat", "Done, then a reaction"];
    const gone = ["Trashed chat", "Hidden by label", "Snoozed chat", "Blocked chat", "A space", "Old home"];
    await listed(["Bob Berg", "Hiking group", "Back again", "Moved here"], [...archived, ...gone]);
    step("done, low priority, trashed, snoozed, blocked, hidden and moved chats are not in the inbox");

    const inOrder = async () => {
      await page.waitForFunction(() => {
        const all = [...document.querySelectorAll("#screen .row b")].map((b) => b.textContent);
        const at = (name) => all.findIndex((text) => text.includes(name));
        return at("Pinned long ago") === 0 && at("Newer talk") > 0 && at("Newer talk") < at("Older talk");
      }, undefined, { timeout: 20_000 });
      await page.locator(".row", { hasText: "Older talk" }).getByText("hello from Older talk").waitFor();
    };
    await inOrder();
    const [talk] = (await alice.client.createMessagesRequest(older, null, 30, "b")).chunk.filter((e) => e.type === "m.room.message");
    await bob.client.sendEvent(older, "m.reaction", { "m.relates_to": { rel_type: "m.annotation", event_id: talk.event_id, key: "🎉" } });
    await alice.client.setRoomTopic(older, "another topic");
    await alice.client.setRoomName(older, "Older talk, renamed");
    await see("Older talk, renamed");
    await inOrder();
    step("pinned chats come first, then by last message: reactions, members and state don't move a chat up");

    await page.getByText("coffee").click();
    await see("Saturday");
    await page.keyboard.type(reply);
    await press("Enter");
    if (!(await Promise.race([received, pause(30_000).then(() => false)]))) {
      throw new Error("The other client did not decrypt the reply");
    }
    await shot("chat");
    step("the reply arrived encrypted, and the other client read it");
    await phone("GoBack");

    await phone("GoBack").catch(() => {});
    await restarts({ page, alice, bob, chat, group, archived, gone, listed, press, phone, see, title, message, shot, hide, reply });
    await page.getByText(/^WhatsApp · /).click();
    await see("Delivered");
    await see("Not encrypted");
    await shot("bridged");
    step("a bridged chat shows its network, delivery and that it isn't encrypted");
    await phone("GoBack");

    await page.getByText("Hiking group").click();
    await message("walk 25").waitFor();
    await olderByKeys(page, phone, press);
    await message(/^walk 1Bob/).waitFor({ state: "attached" });
    if (await page.getByText("Can't read").count()) throw new Error("Older messages can't be decrypted");
    step("older messages load, and the key backup decrypts them");
    await phone("GoBack");

    await phone("SoftLeft");
    await page.getByText("Archived chats").click();
    await see("Old project");
    await listed(archived, [...gone, "Back again", "Bob Berg"]);
    step("low priority and done chats are listed apart, and a state change or reaction doesn't bring one back");
    await press("Backspace");
    await title(/^Chats$/);
    await bob.client.sendTextMessage(finished, "are you there after all?");
    await see("are you there after all?");
    await alice.client.setRoomAccountData(finished, "com.beeper.inbox.done", { at_ts: Date.now() + 500 });
    await page.getByText("are you there after all?").waitFor({ state: "detached" });
    step("a new message brings a done chat back, and marking it done takes it out, while the list is open");
    await bob.client.sendTextMessage(chat, "Are you there?");
    await noted("Are you there?");
    const [first] = (await notes()).filter((n) => n.body === "Are you there?");
    if (first.title !== "Bob Berg" || first.tag !== chat) throw new Error(`Notified as ${JSON.stringify(first)}`);
    await alice.client.setRoomAccountData(group, "com.beeper.mute", { muted_until: -1 });
    await pause(2000);
    await bob.client.sendTextMessage(group, "muted news");
    await pause(1000);
    await bob.client.sendTextMessage(chat, "after the muted one");
    await noted("after the muted one");
    if ((await notes()).some((n) => n.body.includes("muted news"))) throw new Error("A muted chat notified");
    step("a new encrypted message notifies under the person's name, and a muted chat stays quiet");

    await page.evaluate(() => window.notes.at(-1).onclick());
    await title("Bob Berg");
    await see("after the muted one");
    if ((await notes()).some((n) => n.tag === chat && !n.closed && n.body === "after the muted one")) {
      throw new Error("The opened chat kept its notification");
    }
    await bob.client.sendTextMessage(chat, "while you look");
    await see("while you look");
    await pause(1000);
    if ((await notes()).some((n) => n.body === "while you look")) throw new Error("The chat on screen notified");
    await hide(true);
    await bob.client.sendTextMessage(chat, "while you are away");
    await noted("while you are away");
    await hide(false);
    await page.waitForFunction(() => window.notes.at(-1).closed);
    step("the chat on screen stays quiet, the app behind notifies, and reading takes the notification away");
    await phone("GoBack");

    await phone("SoftLeft");
    await page.getByText("Notifications: on").click();
    await see("Notifications: off");
    await press("Backspace");
    await bob.client.sendTextMessage(chat, "nobody is told");
    await see("nobody is told");
    await pause(1000);
    if ((await notes()).some((n) => n.body === "nobody is told")) throw new Error("Notified although turned off");
    step("notifications can be turned off");

    const picture = readFileSync(new URL("../public/icon-112.png", import.meta.url));
    const photo = { msgtype: "m.image", body: "a.png", info: { mimetype: "image/png", w: 112, h: 112, size: picture.length } };
    await page.locator(".row", { hasText: "nobody is told" }).click();
    await title("Bob Berg");
    await attach(bob, chat, { ...photo, body: "Our hut", filename: "hut.png" }, picture);
    const recording = readFileSync(new URL("voice.ogg", import.meta.url));
    const voice = { msgtype: "m.audio", body: "Voice message", "org.matrix.msc3245.voice": {}, info: { mimetype: "audio/ogg", duration: 4000 } };
    await attach(bob, chat, voice, recording);
    await attach(bob, chat, { ...photo, body: "spoiled.png" }, picture, true);
    const bubbles = page.locator(".msg[data-media]");
    await bubbles.nth(2).waitFor();
    const loaded = () => page.waitForFunction(() => document.querySelector("img.photo")?.naturalWidth === 112);
    const soft = (label) => page.locator("#sk-ok", { hasText: label }).waitFor();
    const draft = page.getByLabel("Message");
    await draft.fill("half a reply");
    await press("ArrowUp");
    await soft("View");
    await phone("MicrophoneToggle");
    await see("it isn't what was sent");
    await press("Backspace");
    await soft("View");
    await press("ArrowUp");
    await soft("Play");
    await press("ArrowUp");
    await soft("View");
    await shot("media");
    await phone("MicrophoneToggle");
    await loaded();
    await shot("photo");
    await phone("SoftLeft");
    await soft("View");
    if ((await draft.inputValue()) !== "half a reply") throw new Error("Looking at a photo lost the draft");
    step("an encrypted photo opens, back returns to it, and a spoiled one doesn't open");

    await press("ArrowDown");
    await soft("Play");
    await phone("MicrophoneToggle");
    await see(/Playing 0:0\d \/ 0:04/);
    await soft("Pause");
    await shot("voice");
    await phone("MicrophoneToggle");
    await see(/Paused 0:0\d \/ 0:04/);
    await soft("Play");
    step("an encrypted voice message plays and pauses");

    const long = Array.from({ length: 30 }, (_, i) => `line ${i + 1}`).join("\n");
    await bob.client.sendTextMessage(chat, long);
    const tall = message("line 30");
    await tall.waitFor();
    await draft.focus();
    // Where the long message's ends are, against the space the messages have.
    const view = () =>
      tall.evaluate((node) => {
        const box = node.parentElement.getBoundingClientRect();
        const own = node.getBoundingClientRect();
        return { focused: document.activeElement === node, above: box.top - own.top, below: own.bottom - box.bottom };
      });
    await press("ArrowUp");
    let at = await view();
    if (!at.focused || at.below > 1 || at.above <= 0) throw new Error(`Entered a long message at ${JSON.stringify(at)}`);
    for (let i = 0; i < 20 && at.above > 1; i++) {
      await press("ArrowUp");
      at = await view();
      if (!at.focused) throw new Error("The focus left a long message before its start was shown");
    }
    await bob.client.sendTextMessage(chat, "meanwhile");
    await message("meanwhile").waitFor({ state: "attached" });
    if ((await view()).above > 1) throw new Error("A new message moved what was being read");
    await shot("long");
    await press("ArrowUp");
    if ((await view()).focused) throw new Error("The focus stayed on a long message");
    step("a long message scrolls before the focus moves on, and stays put when another arrives");
    await page.keyboard.type(" now");
    await page.waitForTimeout(400);
    if ((await draft.inputValue()) !== "half a reply now") throw new Error(`Typed ${await draft.inputValue()}`);
    step("typing on a message goes to the message box");
    await phone("GoBack");

    const { content_uri } = await bob.client.uploadContent(picture, { type: "image/png" });
    await page.getByText(/^WhatsApp · /).click();
    const rooms = bob.client.getRooms().filter((r) => !r.hasEncryptionStateEvent());
    await bob.client.sendMessage(rooms[0].roomId, { ...photo, url: content_uri });
    await bubbles.first().waitFor();
    await press("ArrowUp");
    await phone("MicrophoneToggle");
    // The server's thumbnail of a picture this small is the picture's own size or less.
    await page.waitForFunction(() => document.querySelector("img.photo")?.naturalWidth > 0);
    await phone("SoftLeft");
    await phone("GoBack");
    step("a photo in a chat that isn't encrypted opens");

    await phone("GoBack");
    await messageActions({ page, alice, bob, older, press, see, title, message, shot });
    await media({ page, alice, bob, press, phone, see, title, message, shot, got, room, step, pause, encrypted });
    await contactNames({ page, alice, press, see, title, message, shot });
    await windowed({ page, alice, bob, press, phone, see, title, message, shot });

    await phone("SoftLeft");
    await page.getByText("Sign out").click();
    await page.getByText("Sign out", { exact: true }).last().click();
    await see("Matrix account");
    step("signed out");
    await endings({ page, alice, press, phone, see, title, shot });

    // A second sign-in, verified by the other device instead of the key. It accepts and confirms by itself.
    let theirs;
    alice.client.on("crypto.verificationRequestReceived", async (request) => {
      request.on("change", () => {
        const verifier = request.verifier;
        if (!verifier || theirs) return;
        theirs = verifier;
        verifier.on("show_sas", (sas) => {
          theirs.emoji = sas.sas.emoji.map(([emoji]) => emoji);
          void sas.confirm();
        });
        verifier.verify().catch(() => {});
      });
      await request.accept();
    });
    await page.getByText("Matrix account").click();
    await page.getByLabel("Server", { exact: true }).fill(HOMESERVER);
    await page.getByLabel("Username or @user:server").fill(alice.username);
    await page.getByLabel("Password").fill(PASSWORD);
    await phone("MicrophoneToggle");
    await page.getByText("Compare emojis").click();
    await see("Same on both devices");
    const shown = await page.locator("#screen").innerText();
    await shot("emoji");
    for (let i = 0; !theirs?.emoji && i < 50; i++) await pause(200);
    if (!theirs?.emoji?.every((emoji) => shown.includes(emoji))) throw new Error("The emojis differ");
    await phone("MicrophoneToggle");
    await see("muted news");
    await page.getByText("Hiking group").click();
    await message("walk 25").waitFor();
    await olderByKeys(page, phone, press);
    await message(/^walk 1Bob/).waitFor({ state: "attached" });
    if (await page.getByText("Can't read").count()) throw new Error("Older messages can't be decrypted");
    step("verified by comparing emojis, and older messages are decrypted");
    if (errors.length) throw new Error(`Errors in the page: ${errors.join("; ")}`);
  } catch (error) {
    await shot("failure");
    throw error;
  } finally {
    await browser.close();
    server.httpServer.close();
  }
}

// The clients keep syncing, so the process is ended rather than left to run out.
main().then(
  () => process.exit(0),
  (error) => {
    console.error(error);
    process.exit(1);
  },
);
