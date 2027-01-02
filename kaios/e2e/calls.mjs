// Calls in Firefox 123 at the phone's size, through a real Synapse, LiveKit and lk-jwt-service (e2e/calls.sh).
// Two instances of the app call each other. With PEER_DIR set, the app also calls with the MatrixRTC core that Samtal
// for Android runs (matrix-rust-rtc's web demo, in its "room state" format), in Chromium.

import { createClient } from "matrix-js-sdk";
import { createHmac } from "node:crypto";
import { mkdirSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { chromium, firefox } from "playwright-core";
import { preview } from "vite";

const HOMESERVER = "http://127.0.0.1:8008";
const SHOTS = new URL("shots/", import.meta.url).pathname;
const PASSWORD = "throwaway-test-password";
const run = Date.now().toString(36);
console.log = console.info = console.debug = console.trace = console.warn = () => {};
const say = (text) => process.stdout.write(`${text}\n`);
const step = (text) => say(`✓ ${text}`);
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function until(what, check, timeout = 30_000) {
  const end = Date.now() + timeout;
  let last;
  while (Date.now() < end) {
    try {
      last = await check();
      if (last) return last;
    } catch (error) {
      last = error.message;
    }
    await pause(250);
  }
  throw new Error(`Timed out: ${what} (last: ${JSON.stringify(last)})`);
}

async function person(name, displayName) {
  const username = `${name}-${run}`;
  const account = await createClient({ baseUrl: HOMESERVER }).registerRequest({
    username,
    password: PASSWORD,
    auth: { type: "m.login.dummy" },
  });
  const keys = {};
  const client = createClient({
    baseUrl: HOMESERVER,
    userId: account.user_id,
    deviceId: account.device_id,
    accessToken: account.access_token,
    cryptoCallbacks: { getSecretStorageKey: async ({ keys: asked }) => [Object.keys(asked)[0], keys.key] },
  });
  await client.initRustCrypto({ useIndexedDB: false });
  await client.startClient();
  await new Promise((resolve) => client.once("sync", resolve));
  await client.setDisplayName(displayName);
  // A recovery key, so that the app can verify itself: others ignore an unverified device's media keys.
  const crypto = client.getCrypto();
  const recovery = await crypto.createRecoveryKeyFromPassphrase();
  keys.key = recovery.privateKey;
  await crypto.bootstrapCrossSigning({
    authUploadDeviceSigningKeys: (upload) =>
      upload({ type: "m.login.password", identifier: { type: "m.id.user", user: username }, password: PASSWORD }),
  });
  await crypto.bootstrapSecretStorage({
    createSecretStorageKey: async () => recovery,
    setupNewSecretStorage: true,
    setupNewKeyBackup: true,
  });
  return { client, username, userId: account.user_id, recovery: recovery.encodedPrivateKey };
}

async function directChat(owner, guestId, join) {
  const { room_id } = await owner.client.createRoom({
    preset: "trusted_private_chat",
    is_direct: true,
    invite: [guestId],
    initial_state: [{ type: "m.room.encryption", state_key: "", content: { algorithm: "m.megolm.v1.aes-sha2" } }],
  });
  await join(room_id);
  await owner.client.sendTextMessage(room_id, "hello").catch(() => {});
  return room_id;
}

/** What the SFU says is in its rooms: identities and whether each track is end-to-end encrypted. */
async function sfuParticipants() {
  const call = async (method, body, video) => {
    const part = (value) => Buffer.from(JSON.stringify(value)).toString("base64url");
    const now = Math.floor(Date.now() / 1000);
    const data = `${part({ alg: "HS256", typ: "JWT" })}.${part({ iss: "devkey", nbf: now - 10, exp: now + 60, video })}`;
    const jwt = `${data}.${createHmac("sha256", "kaios-calls-livekit-secret-0123456789").update(data).digest("base64url")}`;
    const response = await fetch(`http://127.0.0.1:7880/twirp/livekit.RoomService/${method}`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${jwt}` },
      body: JSON.stringify(body),
    });
    if (!response.ok) throw new Error(`${method}: ${response.status}`);
    return response.json();
  };
  const all = [];
  for (const room of (await call("ListRooms", {}, { roomList: true })).rooms ?? []) {
    const found = await call("ListParticipants", { room: room.name }, { roomAdmin: true, room: room.name });
    for (const p of found.participants ?? []) {
      all.push({ identity: p.identity, tracks: (p.tracks ?? []).map((t) => `${t.type ?? "AUDIO"}:${t.encryption ?? "NONE"}`) });
    }
  }
  return all;
}

const errors = [];

async function phone(browser, who, chatText) {
  const context = await browser.newContext({ viewport: { width: 240, height: 320 }, deviceScaleFactor: 2 });
  const page = await context.newPage();
  page.on("pageerror", (error) => errors.push(`${who.username}: ${error.message}`));
  const logs = [];
  page.on("console", (message) => logs.push(`${message.type()}: ${message.text().slice(0, 300)}`));
  page.setDefaultTimeout(90_000);
  const began = Date.now();
  const key = async (name) => {
    await page.evaluate(
      (k) => document.activeElement.dispatchEvent(new KeyboardEvent("keydown", { key: k, bubbles: true, cancelable: true })),
      name,
    );
    await page.waitForTimeout(300);
  };
  // What the app asks the microphone for.
  await page.addInitScript(() => {
    const ask = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
    navigator.mediaDevices.getUserMedia = (constraints) => {
      if (constraints.audio) window.microphone = constraints.audio;
      return ask(constraints);
    };
  });
  await page.goto("http://127.0.0.1:4317/");
  await page.getByText("Matrix account").click();
  await page.getByLabel("Server", { exact: true }).fill(HOMESERVER);
  await page.getByLabel("Username or @user:server").fill(who.username);
  await page.getByLabel("Password").fill(PASSWORD);
  await key("MicrophoneToggle");
  await page.getByText("Type the recovery key").click();
  await page.getByLabel("Recovery key or passphrase").fill(who.recovery);
  await key("Enter");
  await page.locator("#title", { hasText: /^Chats$/ }).waitFor();
  say(`  signed in and verified in ${Math.round((Date.now() - began) / 1000)} s`);
  const title = (text) => page.locator("#title", { hasText: text }).waitFor();
  const openChat = async () => {
    await page.locator(".row", { hasText: chatText }).click();
    await page.locator(".composer input").waitFor();
  };
  const chatAgain = () => page.locator(".composer input").waitFor();
  const phase = (value) => page.locator(`[data-phase="${value}"]`).waitFor();
  const level = () => page.evaluate(() => Number(document.querySelector("[data-level]")?.dataset.level ?? -1));
  const place = async (kind = "Voice call") => {
    await key("SoftRight");
    await page.getByText(kind).click();
  };
  const shot = (name) => page.screenshot({ path: `${SHOTS}call-${name}.png` });
  return { page, logs, key, title, chatAgain, openChat, phase, level, place, shot };
}

async function betweenPhones(browser, alice, bob) {
  const a = await phone(browser, alice, "Bob");
  const b = await phone(browser, bob, "Alice");
  await a.openChat();
  await b.openChat();
  await b.page.locator(".composer input").fill("half typed");

  await a.place();
  await b.title("Voice call");
  await b.page.getByText("is calling").waitFor();
  await b.shot("incoming");
  await b.key("Call");
  await a.phase("connected");
  await b.phase("connected");
  step("one phone calls, the other rings and answers");
  for (const one of [a, b]) {
    const asked = await one.page.evaluate(() => window.microphone);
    if (asked?.autoGainControl !== false) throw new Error(`The microphone was asked for with ${JSON.stringify(asked)}`);
  }
  step("calls ask for the microphone without automatic gain control");
  if (process.env.DEBUG_CALLS) {
    await pause(8000);
    say(JSON.stringify([await a.level(), await b.level(), await sfuParticipants(), await a.page.locator("#screen").innerText(), await b.page.locator("#screen").innerText()]));
    for (const p of [a, b]) say("--- " + p.logs.filter((l) => /^(warn|error)|e2ee|cryptor|key|worklet|Audio/i.test(l)).slice(-30).join("\n"));
  }
  await until("sound in both earpieces", async () => (await a.level()) > 0.05 && (await b.level()) > 0.05);
  step("both hear the other through the earpiece path (decrypted, decoded, resampled)");
  const there = await until("both on the SFU", async () => {
    const found = await sfuParticipants();
    return found.length === 2 && found.every((p) => p.tracks.length) && found;
  });
  if (!there.every((p) => p.tracks.every((t) => t.endsWith(":GCM")) && p.identity.includes(":"))) {
    throw new Error(`On the SFU: ${JSON.stringify(there)}`);
  }
  step(`the SFU sees ${there.map((p) => p.tracks.join(",")).join(" and ")}, identities {user}:{device}`);
  await a.shot("connected");

  await a.key("MicrophoneToggle");
  await a.page.locator("#sk-ok", { hasText: "Unmute" }).waitFor();
  await until("silence when muted", async () => (await b.level()) < 0.01);
  await a.key("MicrophoneToggle");
  await until("sound again", async () => (await b.level()) > 0.05);
  step("mute silences the other side's earpiece, unmute brings it back");

  await b.key("SoftLeft");
  await b.page.locator("#sk-left", { hasText: "Earpiece" }).waitFor();
  if ((await b.page.evaluate(() => document.title)) !== "Samtal") throw new Error("lost");
  await b.key("SoftLeft");
  await b.page.locator("#sk-left", { hasText: "Speaker" }).waitFor();
  await until("earpiece again", async () => (await b.level()) > 0.05);
  step("speaker and back to the earpiece");

  await a.key("SoftRight");
  await b.chatAgain();
  if ((await b.page.locator(".composer input").inputValue()) !== "half typed") throw new Error("The call lost the draft");
  await a.chatAgain();
  await until("nobody left on the SFU", async () => (await sfuParticipants()).length === 0);
  const members = async (room) => (await alice.client.roomState(room)).filter((e) => e.type === "org.matrix.msc3401.call.member");
  step("hanging up ends the call on both sides");

  await a.place();
  await b.title("Voice call");
  await b.key("SoftLeft");
  await a.page.getByText("Call declined").waitFor();
  await a.chatAgain();
  await b.title("Alice");
  step("a declined call says so to the caller");

  await a.place();
  await b.title("Voice call");
  await a.key("EndCall");
  await b.title("Alice");
  step("a caller who gives up stops the ringing");

  await a.place("Video call");
  await b.title("Video call");
  await b.key("MicrophoneToggle");
  for (const p of [a, b]) {
    await p.phase("connected");
    await until("the other's picture", () =>
      p.page.evaluate(() => {
        const video = document.querySelector("video.theirs");
        return video && video.videoWidth > 0 && video.currentTime > 0;
      }));
  }
  await a.shot("video");
  await until("sound on a video call", async () => {
    await b.key("SoftLeft");
    return true;
  });
  await until("sound in the earpiece during video", async () => (await b.level()) > 0.05);
  step("a video call shows both pictures, encrypted");
  await a.key("SoftRight");
  await b.title("Alice");
  return { members };
}

async function withAndroidCore(browser, alice, peerDir) {
  const { createServer } = await import(pathToFileURL(`${peerDir}/node_modules/vite/dist/node/index.js`));
  const vite = await createServer({ root: peerDir, configFile: `${peerDir}/vite.config.mjs`, server: { port: 5199, host: "127.0.0.1" }, logLevel: "error" });
  await vite.listen();
  const other = await chromium.launch({ args: ["--allow-loopback-in-peer-connection", "--disable-features=WebRtcHideLocalIpsWithMdns", "--autoplay-policy=no-user-gesture-required"] });
  const events = [];
  const peerLog = [];
  const peer = await (await other.newContext()).newPage();
  peer.on("console", (m) => peerLog.push(m.text().slice(0, 400)));
  peer.on("pageerror", (e) => peerLog.push(`pageerror: ${e.message}`));
  await peer.exposeFunction("__onWebPeerEvent", (line) => events.push(JSON.parse(line)));
  await peer.goto("http://127.0.0.1:5199/?test=1");
  const command = (value) => peer.evaluate((json) => window.webPeer.command(json), JSON.stringify(value));
  const event = (name, check = () => true) =>
    until(`peer event ${name}`, () => events.find((e) => e.event === name && check(e)), 45_000);
  try {
    await event("page_ready");
    await command({ cmd: "login", homeserver: HOMESERVER });
    const { user_id: peerId } = await event("ready");
    const room = await directChat(alice, peerId, (id) => command({ cmd: "join_room", roomId: id }));
    await alice.client.setRoomName(room, "Android core");
    const a = await phone(browser, alice, "Android core");
    await a.openChat();

    const heard = async (label) => {
      await a.phase("connected");
      const mine = await until("the app's identity", () => events.find((e) => e.event === "track_subscribed" && e.identity.startsWith(`${alice.userId}:`)));
      await event("key_imported", (e) => e.identity === mine.identity);
      await event("audio_rms", (e) => e.identity === mine.identity && e.value > e.floor);
      await until("the peer's sound in the app's earpiece", async () => (await a.level()) > 0.05);
      step(`${label}: each decrypts and hears the other`);
    };

    // The app calls; the core joins.
    await a.place();
    await a.page.getByText("Calling…").waitFor();
    await command({ cmd: "join", roomId: room, compat: "room_state", publish: { tone: true } });
    await heard("app calls, Android's core answers");
    await a.shot("android-core");
    await a.key("SoftRight");
    await command({ cmd: "leave" });
    await a.chatAgain();
    await until("SFU empty", async () => (await sfuParticipants()).length === 0);

    // The core is there first; the app joins, or is rung.
    events.length = 0;
    await command({ cmd: "join", roomId: room, compat: "room_state", publish: { tone: true } });
    await pause(3000);
    const rung = (await a.page.locator("#title").innerText()).endsWith("call");
    if (rung) await a.key("MicrophoneToggle");
    else await a.place();
    await heard(`Android's core is in the call first, the app ${rung ? "is rung and answers" : "joins (the web binding sends no ring)"}`);
    await command({ cmd: "leave" });
    await a.chatAgain();
    step("the app ends the call when the core leaves");
  } catch (error) {
    say(`--- peer events\n${JSON.stringify(events).slice(-2000)}\n--- peer log\n${peerLog.slice(-60).join("\n")}`);
    throw error;
  } finally {
    await other.close();
    await vite.close();
  }
}

async function main() {
  mkdirSync(SHOTS, { recursive: true });
  const server = await preview({ root: new URL("..", import.meta.url).pathname, preview: { host: "127.0.0.1", port: 4317, strictPort: true } });
  const browser = await firefox.launch({
    firefoxUserPrefs: {
      "media.navigator.streams.fake": true,
      "media.navigator.permission.disabled": true,
      "media.peerconnection.ice.loopback": true,
      "media.peerconnection.ice.obfuscate_host_addresses": false,
      "media.autoplay.default": 0,
    },
  });
  say(`Firefox ${browser.version()}`);
  try {
    const alice = await person("alice", "Alice");
    const bob = await person("bob", "Bob");
    await directChat(bob, alice.userId, (id) => alice.client.joinRoom(id));
    if (!process.env.ONLY_PEER) await betweenPhones(browser, alice, bob);
    if (process.env.PEER_DIR) await withAndroidCore(browser, alice, process.env.PEER_DIR);
    if (errors.length) throw new Error(`Errors in the pages: ${errors.join("; ")}`);
  } catch (error) {
    for (const [i, context] of browser.contexts().entries()) {
      for (const page of context.pages()) await page.screenshot({ path: `${SHOTS}call-failure-${i}.png` }).catch(() => {});
    }
    throw error;
  } finally {
    await browser.close();
    server.httpServer.close();
  }
}

main().then(
  () => process.exit(0),
  (error) => {
    console.error(error);
    process.exit(1);
  },
);
