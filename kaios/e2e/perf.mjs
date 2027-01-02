// How long a cold start takes to show a chat that can be read and written in, on an account with thousands of chats.
//
//   node e2e/perf.mjs seed                 fills a throwaway server (e2e/server.sh) and writes PERF_STATE
//   node e2e/perf.mjs measure <kaios dir>  signs the build in <kaios dir>/dist in and times restarts of it
//
// ROOMS (2400), RUNS (3), DELAY_MS (added to every request, 600), HOMESERVER, APP_PORT, PERF_STATE.
// To stand in for a phone, give the measuring container less processor once it says "settled":
// podman update --cpus=0.15 <container>.

import { createClient } from "matrix-js-sdk";
import { readdirSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { firefox } from "playwright-core";
import { preview } from "vite";

const HOMESERVER = process.env.HOMESERVER ?? "http://127.0.0.1:8008";
const APP_PORT = Number(process.env.APP_PORT ?? 4317);
const ROOMS = Number(process.env.ROOMS ?? 2400);
const RUNS = Number(process.env.RUNS ?? 3);
const DELAY = Number(process.env.DELAY_MS ?? 600);
const STATE = process.env.PERF_STATE ?? new URL("perf-state.json", import.meta.url).pathname;
const PASSWORD = "throwaway-test-password";
const ENCRYPTED = { type: "m.room.encryption", state_key: "", content: { algorithm: "m.megolm.v1.aes-sha2" } };
console.log = console.info = console.debug = console.trace = console.warn = () => {};
const say = (text) => process.stdout.write(`${text}\n`);
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function call(token, method, path, body) {
  for (let tries = 0; ; tries++) {
    const response = await fetch(`${HOMESERVER}/_matrix/client/v3${path}`, {
      method,
      headers: { ...(token && { Authorization: `Bearer ${token}` }), "Content-Type": "application/json" },
      body: body && JSON.stringify(body),
    }).catch((error) => ({ ok: false, status: 0, text: async () => String(error) }));
    if (response.ok) return response.json();
    if (tries > 5) throw new Error(`${method} ${path}: ${response.status} ${await response.text()}`);
    await pause(1000);
  }
}

const register = (username) => call(null, "POST", "/register", { username, password: PASSWORD, auth: { type: "m.login.dummy" } });

/** A client with encryption, for the person whose messages the app has to decrypt. */
async function client(account, keys = {}) {
  const made = createClient({
    baseUrl: HOMESERVER,
    userId: account.user_id,
    deviceId: account.device_id,
    accessToken: account.access_token,
    cryptoCallbacks: { getSecretStorageKey: async ({ keys: asked }) => [Object.keys(asked)[0], keys.key] },
  });
  await made.initRustCrypto({ useIndexedDB: false });
  await made.startClient({ initialSyncLimit: 3 });
  await new Promise((resolve) => made.once("sync", resolve));
  return made;
}

async function seed() {
  const run = Date.now().toString(36);
  const [alice, bulk, carol] = await Promise.all(["alice", "bulk", "carol"].map((name) => register(`${name}-${run}`)));
  const keys = {};
  const mine = await client(alice, keys);
  const crypto = mine.getCrypto();
  const recovery = await crypto.createRecoveryKeyFromPassphrase();
  keys.key = recovery.privateKey;
  await crypto.bootstrapCrossSigning({
    authUploadDeviceSigningKeys: (upload) =>
      upload({ type: "m.login.password", identifier: { type: "m.id.user", user: `alice-${run}` }, password: PASSWORD }),
  });
  await crypto.bootstrapSecretStorage({ createSecretStorageKey: async () => recovery, setupNewSecretStorage: true, setupNewKeyBackup: true });

  const encryptedChats = 30;
  const chat = async (owner, name, extra = []) => {
    const { room_id: id } = await call(owner.access_token, "POST", "/createRoom", {
      name,
      invite: [alice.user_id],
      initial_state: [ENCRYPTED, ...extra],
    });
    await call(alice.access_token, "POST", `/rooms/${id}/join`, {});
    return id;
  };
  let next = 0;
  const bridge = { type: "m.bridge", state_key: "perf", content: { protocol: { id: "whatsapp" }, bridgebot: bulk.user_id, "com.beeper.room_type": "group" } };
  // What the inbox leaves out must not use up the window of rooms that is loaded: most of the newest chats are
  // archived, hidden by a label or in the trash, and a few of the oldest are pinned.
  const plain = ROOMS - encryptedChats;
  const newest = plain - Math.min(600, plain >> 1);
  const trashed = {};
  const mark = async (i, id) => {
    const tag = (name) => call(alice.access_token, "PUT", `/user/${encodeURIComponent(alice.user_id)}/rooms/${id}/tags/${name}`, {});
    if (i < 10) await tag("m.favourite");
    else if (i < newest || i % 4 === 0) return;
    else if (i % 4 === 1) await tag("m.lowpriority");
    else if (i % 4 === 2) await tag("u.hidden");
    else trashed[id] = { trashed_at: Date.now() };
  };
  const worker = async () => {
    for (let i; (i = next++) < plain; ) {
      const id = await chat(bulk, `Chat ${i}`, [bridge]);
      for (let m = 0; m < 3; m++) {
        await call(bulk.access_token, "PUT", `/rooms/${id}/send/m.room.message/${run}-${i}-${m}`, { msgtype: "m.text", body: `message ${m} of chat ${i}` });
      }
      await mark(i, id);
      if (i % 200 === 0) say(`${i} rooms`);
    }
  };
  await Promise.all(Array.from({ length: 12 }, worker));
  const data = (type, content) => call(alice.access_token, "PUT", `/user/${encodeURIComponent(alice.user_id)}/account_data/${type}`, content);
  await data("dev.send.labels", { labels: { "u.hidden": { hidden: true } } });
  await data("dev.send.trash", { rooms: trashed });

  // The newest chats, with messages that only the account's keys open.
  const ids = [];
  for (let i = 0; i < encryptedChats; i++) ids.push(await chat(carol, `Friend ${i}`));
  const theirs = await client(carol);
  await pause(3000);
  for (const [i, id] of ids.entries()) {
    for (let m = 0; m < 10; m++) await theirs.sendTextMessage(id, `secret ${m} for friend ${i}`);
    await pause(50);
  }
  await pause(20_000);
  writeFileSync(STATE, JSON.stringify({ run, carol, room: ids.at(-1), name: `Friend ${encryptedChats - 1}`, recovery: recovery.encodedPrivateKey, username: `alice-${run}` }));
  say("seeded");
}

/** In the page: does what someone waiting would do, as early as it can be done, and notes when each thing worked. */
function probe({ name, older, fresh, typed }) {
  const marks = (window.marks = { gap: 0, typingGap: 0 });
  const mark = (name) => (marks[name] ??= performance.now());
  let last = performance.now();
  let pressed = 0;
  const key = (target, name) => target.dispatchEvent(new KeyboardEvent("keydown", { key: name, bubbles: true, cancelable: true }));
  setInterval(() => {
    if (window.done) return;
    const now = performance.now();
    if (!marks.loaded) {
      if (now - last > 250) (marks.gaps ??= []).push([Math.round(last), Math.round(now - last)]);
      marks.gap = Math.max(marks.gap, now - last - 50);
      if (marks.typeable) marks.typingGap = Math.max(marks.typingGap, now - last - 50);
    }
    last = now;
    const screen = document.getElementById("screen");
    if (!screen) return;
    const input = screen.querySelector(".composer input");
    const rows = screen.querySelectorAll(".row[data-id]");
    if (rows.length) mark("list");
    if (!input) {
      const row = [...rows].find((one) => one.textContent.includes(name));
      if (row && now - pressed > 1000) {
        pressed = now;
        row.focus();
        key(row, "Enter");
      }
      return;
    }
    const messages = [...screen.querySelectorAll(".msg")].map((node) => node.textContent);
    if (messages.some((text) => text.includes(older))) mark("readable");
    if (messages.some((text) => text.includes(fresh))) mark("newest");
    if (!marks.typeable) {
      input.focus();
      input.value = typed;
      input.dispatchEvent(new Event("input"));
      mark("typeable");
      key(input, "Enter");
    }
    if (!screen.textContent.includes("Updating…") && document.getElementById("title").textContent !== "Opening…") mark("loaded");
  }, 50);
}

async function measure(dir) {
  const state = JSON.parse(readFileSync(STATE, "utf8"));
  // A device of its own: the one that seeded took its keys with it.
  const login = { type: "m.login.password", identifier: { type: "m.id.user", user: state.carol.user_id }, password: PASSWORD };
  const theirs = await client(await call(null, "POST", "/login", login));
  const server = await preview({ root: dir, preview: { host: "127.0.0.1", port: APP_PORT, strictPort: true } });
  const profile = `/tmp/perf-profile-${APP_PORT}`;
  rmSync(profile, { recursive: true, force: true });
  const app = `http://127.0.0.1:${APP_PORT}/`;
  const launch = async () => {
    const context = await firefox.launchPersistentContext(profile, { viewport: { width: 240, height: 320 } });
    context.setDefaultTimeout(900_000);
    return context;
  };

  // The build's files, to say how much the first screen has to load.
  const index = readFileSync(`${dir}/dist/index.html`, "utf8");
  const entry = [...index.matchAll(/(?:src|href)="\.\/(assets\/[^"]+\.(?:js|css))"/g)].map((found) => statSync(`${dir}/dist/${found[1]}`).size);
  say(`first load: ${(entry.reduce((a, b) => a + b, 0) / 1024).toFixed(0)} KB of scripts and styles`);
  say(`all scripts: ${readdirSync(`${dir}/dist/assets`).filter((f) => f.endsWith(".js")).length} files`);

  let context = await launch();
  let page = context.pages()[0] ?? (await context.newPage());
  let began = Date.now();
  await page.goto(app);
  await page.getByText("Matrix account").click();
  await page.getByLabel("Server", { exact: true }).fill(HOMESERVER);
  await page.getByLabel("Username or @user:server").fill(state.username);
  await page.getByLabel("Password").fill(PASSWORD);
  await page.getByLabel("Password").focus();
  await page.keyboard.press("Enter");
  await page.getByText("Type the recovery key").click();
  await page.getByLabel("Recovery key or passphrase").fill(state.recovery);
  await page.keyboard.press("Enter");
  // With this many chats the account's own keys can take a while to be known, and the first try is refused.
  for (let tries = 0; tries < 30; tries++) {
    if (await page.getByText(state.name).first().waitFor({ timeout: 20_000 }).then(() => true, () => false)) break;
    const refused = await page.locator(".note.error").innerText({ timeout: 1000 }).catch(() => "");
    if (!refused) continue;
    say(`verifying was refused: ${refused}`);
    await page.getByLabel("Recovery key or passphrase").focus();
    await page.keyboard.press("Enter");
  }
  await page.getByText(state.name).first().waitFor();
  say(`signed in after ${((Date.now() - began) / 1000).toFixed(0)} s`);
  // A message that every later launch has saved, to be read.
  const older = `older ${Date.now()}`;
  await theirs.sendTextMessage(state.room, older);
  // Time for the SDK to save, and for the snapshot.
  await pause(45_000);
  await context.close();
  say("settled");
  await pause(10_000);

  const results = [];
  for (let i = 0; i < RUNS; i++) {
    const fresh = `fresh ${Date.now()}`;
    const typed = `typed ${Date.now()}`;
    await theirs.sendTextMessage(state.room, fresh);
    await pause(3000);
    context = await launch();
    await context.route("**/_matrix/**", async (route) => {
      await pause(DELAY);
      await route.continue().catch(() => {});
    });
    await context.addInitScript(probe, { name: state.name, older, fresh, typed });
    page = context.pages()[0] ?? (await context.newPage());
    await page.goto(app);
    await page
      .waitForFunction(() => window.marks.loaded && window.marks.readable && window.marks.newest, undefined, { polling: 500, timeout: 240_000 })
      .catch(async (error) => {
        await page.screenshot({ path: `${STATE}.stuck.png` });
        say(`stuck at ${JSON.stringify(await page.evaluate(() => window.marks))}`);
        throw error;
      });
    const origin = await page.evaluate(() => performance.timeOrigin);
    let sent;
    for (let tries = 0; !sent && tries < 600; tries++) {
      for (const event of theirs.getRoom(state.room).getLiveTimeline().getEvents()) {
        await theirs.decryptEventIfNeeded(event);
        if (event.getContent().body === typed) sent = event;
      }
      await pause(500);
    }
    const marks = await page.evaluate(() => window.marks);
    const result = { ...marks, sent: sent ? sent.getTs() - origin : NaN, encrypted: sent?.isEncrypted() };
    results.push(result);
    say(`run ${i + 1}: ${JSON.stringify(result, (_, v) => (typeof v === "number" ? Math.round(v) : v))}`);
    // The window must not have been used up by what the inbox leaves out.
    await page.evaluate(() => (window.done = true));
    await page.getByLabel("Message").fill("");
    await page.getByLabel("Message").press("Backspace");
    await page.locator("#title", { hasText: /^Chats$/ }).waitFor();
    const rows = await page.locator("#screen .row[data-id] b").allInnerTexts();
    const left = rows.filter((row) => / Chat (\d+)/.test(row)).map((row) => Number(/ Chat (\d+)/.exec(row)[1]));
    const newest = ROOMS - 30 - Math.min(600, (ROOMS - 30) >> 1);
    const wrong = left.filter((i) => i >= newest && i % 4 !== 0);
    say(`listed: ${rows.length} rows, of which left out by the inbox: ${wrong.length}`);
    // For the next launch to start from.
    await pause(30_000);
    await context.close();
  }
  for (const name of ["list", "readable", "typeable", "newest", "loaded", "sent", "gap", "typingGap"]) {
    const sorted = results.map((one) => one[name]).sort((a, b) => a - b);
    say(`median ${name}: ${(sorted[Math.floor(sorted.length / 2)] / 1000).toFixed(1)} s`);
  }
  server.httpServer.close();
}

const [what, dir] = process.argv.slice(2);
(what === "seed" ? seed() : measure(dir ?? new URL("..", import.meta.url).pathname)).then(
  () => process.exit(0),
  (error) => {
    process.stderr.write(`${error.stack}\n`);
    process.exit(1);
  },
);
