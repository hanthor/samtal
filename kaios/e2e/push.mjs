// Web Push end to end, with nothing outside this computer: a homeserver (e2e/server.sh with SERVER_NETWORK=host, so
// that it reaches the gateway) pushes to push-gateway/, which pushes to the made-up push service below, which hands
// the push to the built app's service worker in Firefox 123 (the engine line of KaiOS 4), with the app closed.
// Needs `npm run build` and Playwright's Firefox. `AESGCM=1` sends the older encryption, as to KaiOS's servers.

import { createPublicKey, randomUUID, verify } from "node:crypto";
import { createRequire } from "node:module";
import { createServer } from "node:http";
import assert from "node:assert/strict";
import { firefox } from "playwright-core";
import { preview } from "vite";

import gateway from "../../push-gateway/src/index.js";

const { wsServer: WebSocketServer } = createRequire(import.meta.url)("playwright-core/lib/utilsBundle");

const HOMESERVER = process.env.HOMESERVER ?? "http://127.0.0.1:8008";
const PUSH_PORT = Number(process.env.PUSH_PORT ?? 18036);
const GATEWAY_PORT = Number(process.env.GATEWAY_PORT ?? 18037);
const PUSH = `http://127.0.0.1:${PUSH_PORT}`;
const GATEWAY = `http://127.0.0.1:${GATEWAY_PORT}/_matrix/push/v1/notify`;
const step = (text) => process.stdout.write(`✓ ${text}\n`);
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function until(what, answer, seconds = 60) {
  for (const end = Date.now() + seconds * 1000; Date.now() < end; await pause(500)) {
    const found = await answer();
    if (found) return found;
  }
  throw new Error(`Timed out: ${what}`);
}

const body = async (request) => Buffer.concat(await request.toArray());

// The push service: Firefox's side is a WebSocket, a sender's an HTTP POST (RFC 8030).
const channels = new Map();
const delivered = [];
let phone;
const pushService = createServer(async (request, response) => {
  const channel = channels.get(request.url.slice("/wpush/v2/".length));
  const data = await body(request);
  if (!channel) return response.writeHead(410).end();
  // VAPID: signed for this service with the key that the subscription was made with.
  const header = request.headers.authorization;
  const [, token] = /^(?:vapid t=|WebPush )([\w.-]+)/.exec(header);
  const [head, claims, signature] = token.split(".");
  const raw = Buffer.from(channel.key, "base64url");
  const key = createPublicKey({ format: "jwk", key: { kty: "EC", crv: "P-256", x: raw.subarray(1, 33).toString("base64url"), y: raw.subarray(33).toString("base64url") } });
  assert.ok(verify("sha256", Buffer.from(`${head}.${claims}`), { key, dsaEncoding: "ieee-p1363" }, Buffer.from(signature, "base64url")));
  assert.equal(JSON.parse(Buffer.from(claims, "base64url")).aud, PUSH);
  delivered.push({ coding: request.headers["content-encoding"], data });
  const headers = { encoding: request.headers["content-encoding"], encryption: request.headers.encryption, crypto_key: request.headers["crypto-key"] };
  phone.send(JSON.stringify({ messageType: "notification", channelID: channel.id, version: randomUUID(), data: data.toString("base64url"), headers }));
  response.writeHead(201).end();
});
new WebSocketServer({ server: pushService }).on("connection", (socket) => {
  phone = socket;
  socket.on("message", (text) => {
    const said = JSON.parse(text);
    const answer = (more) => socket.send(JSON.stringify({ messageType: said.messageType, status: 200, ...more }));
    if (said.messageType === "hello") answer({ uaid: said.uaid || randomUUID().replaceAll("-", ""), use_webpush: true, broadcasts: {} });
    else if (said.messageType === "register") {
      const name = randomUUID().replaceAll("-", "");
      channels.set(name, { id: said.channelID, key: said.key });
      answer({ channelID: said.channelID, pushEndpoint: `${PUSH}/wpush/v2/${name}` });
    } else if (said.messageType === "unregister") answer({ channelID: said.channelID });
    else if (said.messageType === undefined) socket.send("{}");
  });
});

// The gateway, as the Cloudflare worker runs it, with a key made for this run.
const vapid = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign"]);
const env = {
  VAPID_KEY: JSON.stringify(await crypto.subtle.exportKey("jwk", vapid.privateKey)),
  CONTACT: "https://example.org",
  TEST_PUSH_ORIGIN: PUSH,
  TEST_PUSH_AESGCM: process.env.AESGCM ?? "",
};
const fromHomeserver = [];
const gatewayServer = createServer(async (request, response) => {
  const data = request.method === "POST" ? await body(request) : undefined;
  if (data && request.headers["user-agent"]?.startsWith("Synapse")) fromHomeserver.push(JSON.parse(data).notification);
  const answer = await gateway.fetch(new Request(new URL(request.url, GATEWAY), { method: request.method, body: data }), env);
  response.writeHead(answer.status, Object.fromEntries(answer.headers)).end(await answer.text());
});

await new Promise((resolve) => pushService.listen(PUSH_PORT, "127.0.0.1", resolve));
await new Promise((resolve) => gatewayServer.listen(GATEWAY_PORT, "127.0.0.1", resolve));

async function matrix(who, method, path, content) {
  const response = await fetch(`${HOMESERVER}/_matrix/client/v3${path}`, {
    method,
    headers: who ? { Authorization: `Bearer ${who.access_token}` } : {},
    body: content && JSON.stringify(content),
  });
  const answer = await response.json();
  assert.ok(response.ok, `${method} ${path}: ${JSON.stringify(answer)}`);
  return answer;
}

const run = Date.now().toString(36);
const register = (name) => matrix(undefined, "POST", "/register", { username: `${name}-${run}`, password: "throwaway-test-password", auth: { type: "m.login.dummy" } });
const me = await register("me");
const bob = await register("bob");
await matrix(bob, "PUT", `/profile/${encodeURIComponent(bob.user_id)}/displayname`, { displayname: "Bob Berg" });
const { room_id: room } = await matrix(bob, "POST", "/createRoom", {
  invite: [me.user_id],
  is_direct: true,
  power_level_content_override: { events: { "org.matrix.msc3401.call.member": 0 } },
});
await matrix(me, "POST", `/join/${encodeURIComponent(room)}`, {});
let sent = 0;
const say = (type, content) => matrix(bob, "PUT", `/rooms/${encodeURIComponent(room)}/send/${type}/${run}-${++sent}`, content);

const site = await preview({ preview: { port: 0, host: "127.0.0.1" } });
const app = site.resolvedUrls.local[0];
const browser = await firefox.launch({
  firefoxUserPrefs: {
    "dom.push.enabled": true,
    "dom.push.connection.enabled": true,
    "dom.push.serverURL": `ws://127.0.0.1:${PUSH_PORT}/`,
    "dom.push.testing.allowInsecureServerURL": true,
    "permissions.default.desktop-notification": 1,
  },
});

try {
  const context = await browser.newContext({ viewport: { width: 240, height: 320 } });
  await context.addInitScript(([session, gatewayUrl]) => {
    if (localStorage.getItem("samtal.session")) return;
    localStorage.setItem("samtal.session", session);
    localStorage.setItem("samtal.push.gateway", gatewayUrl);
  }, [JSON.stringify({ baseUrl: HOMESERVER, userId: me.user_id, deviceId: me.device_id, accessToken: me.access_token }), GATEWAY]);
  const page = await context.newPage();
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.goto(app);

  const pusher = await until("the pusher", async () => (await matrix(me, "GET", "/pushers")).pushers[0]);
  assert.equal(pusher.app_id, "io.github.hanthor.samtal.kaios");
  assert.equal(pusher.data.format, "event_id_only");
  assert.equal(pusher.data.url, GATEWAY);
  assert.ok(pusher.pushkey.startsWith(PUSH));
  step("signing in subscribes and registers an event_id_only pusher");
  // The worker's copy of the chats' names.
  await until("the stored chats", () => page.evaluate(async (id) => {
    const hit = await (await caches.open("samtal.push")).match(new URL("__push_context", location.href).href);
    const context = await hit?.json();
    if (context?.rooms) throw new Error("The chats' names are stored in the clear");
    return context?.sealed?.data;
  }, room));

  // Closed: nothing of the app's is open while the pushes arrive.
  await page.close();
  /** The worker's notifications, read from a page of the same origin that isn't the app. */
  const notifications = async () => {
    const look = await context.newPage();
    await look.goto(new URL("icon-56.png", app).href);
    const found = await look.evaluate(async () => (await (await navigator.serviceWorker.getRegistration()).getNotifications())
      .map((one) => ({ title: one.title, body: one.body, tag: one.tag })));
    await look.close();
    return found;
  };
  const arrived = async (what, count, expected) => {
    await until(`a push for ${what}`, () => delivered.length >= count);
    await pause(2000);
    const all = await notifications();
    assert.ok(all.some((one) => one.title === expected[0] && one.body === expected[1]), `${what}: ${JSON.stringify(all)}`);
  };

  await say("m.room.message", { msgtype: "m.text", body: "a very secret sentence" });
  await arrived("a message", 1, ["Bob Berg", "New message"]);
  step(`a message notifies with the app closed (${delivered[0].coding})`);

  assert.deepEqual(Object.keys(fromHomeserver[0].devices[0].data).sort(), ["default_payload", "format"]);
  assert.ok(!JSON.stringify(fromHomeserver).includes("secret"), "the homeserver sent content to the gateway");
  assert.ok(!("sender" in fromHomeserver[0]) && !("content" in fromHomeserver[0]));
  step("neither the gateway nor the push service is told the content or the sender");

  await matrix(bob, "PUT", `/rooms/${encodeURIComponent(room)}/state/org.matrix.msc3401.call.member/${encodeURIComponent(`_${bob.user_id}_${bob.device_id}`)}`,
    { application: "m.call", call_id: "", device_id: bob.device_id });
  // Encrypted as far as anyone but Bob's phone can tell.
  await say("m.room.encrypted", { algorithm: "m.megolm.v1.aes-sha2", ciphertext: "x", session_id: "x", sender_key: "x", device_id: bob.device_id });
  await arrived("a call", delivered.length + 1, ["Incoming call", "Bob Berg"]);
  step("a call in an encrypted chat rings with the app closed");

  const back = await context.newPage();
  back.on("pageerror", (error) => errors.push(error.message));
  await back.goto(app);
  await back.getByText("Skip for now").click();
  // Options, then the check screen.
  await back.keyboard.press("F1");
  await back.getByText("Push check").click();
  await back.getByText("Server has this pusher: yes").waitFor({ timeout: 30_000 });
  await back.getByText(`Push service: 127.0.0.1:${PUSH_PORT}`).waitFor();
  const before = delivered.length;
  await back.keyboard.press("Enter");
  await back.getByText("Sent. A").waitFor({ timeout: 30_000 });
  await until("the test push", () => delivered.length > before);
  step("the check screen shows the push service and sends itself a test push");
  await back.screenshot({ path: new URL("shots/push-check.png", import.meta.url).pathname });
  await back.keyboard.press("F2"); // Renew
  await back.getByText("Server has this pusher: yes").waitFor({ timeout: 30_000 });
  const pushers = await until("one pusher", async () => {
    const all = (await matrix(me, "GET", "/pushers")).pushers;
    return all.length === 1 && all[0].pushkey !== pusher.pushkey && all;
  });
  assert.equal(pushers.length, 1);
  step("a renewed subscription replaces the pusher");
  assert.deepEqual(errors, []);
} catch (error) {
  process.exitCode = 1;
  process.stdout.write('✗ ' + error.stack + '\n');
} finally {
  await browser.close();
  await site.close();
  pushService.close();
  gatewayServer.close();
  process.exit(process.exitCode ?? 0);
}
