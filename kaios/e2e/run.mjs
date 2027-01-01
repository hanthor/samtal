// The built app in Firefox 123 (the engine line of KaiOS 4), at the phone's screen size, against a real homeserver.
// The other people in the chats are matrix-js-sdk clients in this process, so what the app sends is read back by
// someone else. Needs `npm run build`, a homeserver with open registration (e2e/server.sh) and Playwright's Firefox.

import { createClient, MatrixEventEvent } from "matrix-js-sdk";
import { mkdirSync } from "node:fs";
import { firefox } from "playwright-core";
import { preview } from "vite";

const HOMESERVER = process.env.HOMESERVER ?? "http://127.0.0.1:8008";
const SHOTS = new URL("shots/", import.meta.url).pathname;
const PASSWORD = "throwaway-test-password";
const run = Date.now().toString(36);
// The SDK narrates every request; only the steps and failures are of interest here.
console.log = console.info = console.debug = console.trace = console.warn = () => {};

const say = (text) => process.stdout.write(`${text}\n`);
const step = (text) => say(`✓ ${text}`);
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const people = [];
/** Many screens tall on the phone. */
const LONG = Array.from({ length: 60 }, (_, i) => `Line ${i + 1} of the plan`).join("\n");

async function person(name, displayName, keys = {}) {
  const username = `${name}-${run}`;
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
  await bob.client.sendTextMessage(old, LONG);
  await bob.client.sendTextMessage(old, "That was all");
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
  // Time for the room keys to reach the backup.
  await pause(4000);
  return { alice, bob, chat, recovery: recovery.encodedPrivateKey };
}

async function main() {
  mkdirSync(SHOTS, { recursive: true });
  const { alice, bob, chat, recovery } = await seed();
  const reply = "Sent from the flip phone";
  const received = new Promise((resolve) => {
    bob.client.on(MatrixEventEvent.Decrypted, (event) => {
      if (event.getRoomId() === chat && event.getSender() === alice.userId && event.getContent().body === reply) {
        resolve(event.isEncrypted());
      }
    });
  });

  const server = await preview({ root: new URL("..", import.meta.url).pathname, preview: { host: "127.0.0.1", port: 4317, strictPort: true } });
  const browser = await firefox.launch();
  const page = await browser.newPage({ viewport: { width: 240, height: 320 }, deviceScaleFactor: 2 });
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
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
    await page.goto("http://127.0.0.1:4317/");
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
    if (await page.getByText("Old project").count()) throw new Error("An archived chat is among the others");

    await page.getByText("coffee").click();
    await see("Saturday");
    await page.keyboard.type(reply);
    await press("Enter");
    if (!(await Promise.race([received, pause(30_000).then(() => false)]))) {
      throw new Error("The other client did not decrypt the reply");
    }
    await shot("chat");
    step("the reply arrived encrypted, and the other client read it");
    await phone("SoftRight");

    await page.reload();
    await see(reply);
    step("still signed in after a restart");
    await page.getByText("WhatsApp · Got it").click();
    await see("Delivered");
    await see("Not encrypted");
    await shot("bridged");
    step("a bridged chat shows its network, delivery and that it isn't encrypted");
    await phone("SoftRight");

    await page.getByText("Hiking group").click();
    await message("walk 25").waitFor();
    await phone("SoftLeft");
    await message(/^walk 1Bob/).waitFor({ state: "attached" });
    if (await page.getByText("Can't read").count()) throw new Error("Older messages can't be decrypted");
    step("older messages load, and the key backup decrypts them");
    await phone("SoftRight");

    await phone("SoftLeft");
    await page.getByText("Archived chats").click();
    await see("Old project");
    step("the archived chat is listed apart");

    await page.getByText("Old project").click();
    await message("That was all").waitFor();
    // Which pixel rows of the long message come into view, going up through it and down again.
    const read = async (key) => {
      const rows = new Set();
      let height = 0;
      for (let i = 0; i < 20; i++) {
        if (i) await press(key);
        const part = await page.evaluate(() => {
          const list = document.querySelector(".chat").getBoundingClientRect();
          const long = [...document.querySelectorAll(".msg")].find((node) => node.textContent.startsWith("Line 1 "));
          const { top, height } = long.getBoundingClientRect();
          return { from: Math.max(0, list.top - top), to: Math.min(height, list.bottom - top), height };
        });
        height = part.height;
        for (let y = Math.ceil(part.from); y < part.to; y++) rows.add(y);
      }
      if (height < 640 || rows.size < height - 2) throw new Error(`${key}: ${rows.size} of ${height} px of a long message can be read`);
    };
    await read("ArrowUp");
    await read("ArrowDown");
    // Down ends in the message box, as before.
    if (!(await page.getByLabel("Message").evaluate((node) => node === document.activeElement))) throw new Error("The message box was not reached");
    step("a message taller than the screen can be read from end to end");
    await phone("SoftRight");
    await press("Backspace");
    await title(/^Chats$/);
    await phone("SoftLeft");
    await page.getByText("Sign out").click();
    await page.getByText("Sign out", { exact: true }).last().click();
    await see("Matrix account");
    step("signed out");

    const token = () => page.evaluate(() => JSON.parse(localStorage.getItem("samtal.session")).accessToken);
    const revoke = async () => {
      const headers = { authorization: `Bearer ${await token()}` };
      const answer = await fetch(`${HOMESERVER}/_matrix/client/v3/logout`, { method: "POST", headers });
      if (!answer.ok) throw new Error("The session could not be ended");
    };
    const signIn = async () => {
      await page.getByText("Matrix account").click();
      await page.getByLabel("Server", { exact: true }).fill(HOMESERVER);
      await page.getByLabel("Username").fill(alice.username);
      await page.getByLabel("Password").fill(PASSWORD);
      await press("Enter");
    };
    await signIn();
    await title("Verify this phone");
    await revoke();
    await title("Signed out");
    await page.reload();
    await title("Signed out");
    await shot("signed-out");
    step("a session ended elsewhere says so, at once and after a restart");
    await press("Enter");
    await see("Matrix account");

    // The first sync never gets through, so nothing is stored yet.
    await page.route("**/sync?*", (route) => route.abort());
    await signIn();
    await title("Can't reach the server");
    await shot("unreachable");
    await page.unroute("**/sync?*");
    await title("Verify this phone");
    step("a first sync that fails says so, and goes on when the server answers");
    await phone("SoftLeft");
    await title("Chats");
    await phone("SoftLeft");
    await page.getByText("Sign out").click();
    await page.getByText("Sign out", { exact: true }).last().click();
    await see("Matrix account");

    await page.route("**/sync?*", (route) => route.abort());
    await signIn();
    await title("Can't reach the server");
    await revoke();
    await page.unroute("**/sync?*");
    await page.reload();
    await title("Signed out");
    await press("Enter");
    await see("Matrix account");
    step("an ended session with nothing stored doesn't hang");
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
