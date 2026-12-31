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
    await press("Backspace");
    await title(/^Chats$/);
    await phone("SoftLeft");
    await page.getByText("Sign out").click();
    await page.getByText("Sign out", { exact: true }).last().click();
    await see("Matrix account");
    step("signed out");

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
    await see("walk 25");
    await page.getByText("Hiking group").click();
    await message("walk 25").waitFor();
    await phone("SoftLeft");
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
