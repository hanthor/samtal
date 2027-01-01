import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import gateway from "../src/index.js";
import { encrypt, encryptAesgcm, fromBase64Url, publicKey, toBase64Url, vapidHeader } from "../src/webpush.js";

const ECDH = { name: "ECDH", namedCurve: "P-256" };
const ECDSA = { name: "ECDSA", namedCurve: "P-256" };
const URL_ = "https://push.example.org/_matrix/push/v1/notify";
const TOKEN = "https://fcm.googleapis.com/fcm/send/abc_DEF:123-x";
const realFetch = globalThis.fetch;
const realError = console.error;
let sent, answer, logged, env, vapid, phone, auth, p256dh;

beforeEach(async () => {
  vapid = await crypto.subtle.generateKey(ECDSA, true, ["sign", "verify"]);
  phone = await crypto.subtle.generateKey(ECDH, true, ["deriveBits"]);
  p256dh = new Uint8Array(await crypto.subtle.exportKey("raw", phone.publicKey));
  auth = crypto.getRandomValues(new Uint8Array(16));
  env = { VAPID_KEY: JSON.stringify(await crypto.subtle.exportKey("jwk", vapid.privateKey)), CONTACT: "https://example.org" };
  sent = [];
  logged = [];
  answer = () => new Response(null, { status: 201 });
  globalThis.fetch = async (url, init) => (sent.push({ url, ...init }), answer(url));
  console.error = (line) => logged.push(line);
});
afterEach(() => {
  globalThis.fetch = realFetch;
  console.error = realError;
});

const device = (pushkey = TOKEN, keys = { p256dh: toBase64Url(p256dh), auth: toBase64Url(auth) }) =>
  ({ app_id: "io.github.hanthor.samtal", pushkey, data: { format: "event_id_only", default_payload: keys } });
const post = (notification) => gateway.fetch(new Request(URL_, { method: "POST", body: JSON.stringify({ notification }) }), env);
const event = (...devices) => ({ event_id: "$event", room_id: "!room:example.org", counts: { unread: 2 }, sender: "@bob:example.org", content: { body: "secret" }, devices });

async function bits(salt, secret, info, length) {
  const key = await crypto.subtle.importKey("raw", secret, "HKDF", false, ["deriveBits"]);
  return new Uint8Array(await crypto.subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt, info }, key, length * 8));
}

/** What the phone does with it. */
async function decrypt(body) {
  const text = (value) => new TextEncoder().encode(value);
  const salt = body.slice(0, 16), sender = body.slice(21, 86);
  const shared = new Uint8Array(await crypto.subtle.deriveBits({ name: "ECDH", public: await crypto.subtle.importKey("raw", sender, ECDH, false, []) }, phone.privateKey, 256));
  const secret = await bits(auth, shared, Buffer.concat([text("WebPush: info\0"), p256dh, sender]), 32);
  const key = await crypto.subtle.importKey("raw", await bits(salt, secret, text("Content-Encoding: aes128gcm\0"), 16), "AES-GCM", false, ["decrypt"]);
  const plain = new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv: await bits(salt, secret, text("Content-Encoding: nonce\0"), 12) }, key, body.slice(86)));
  assert.equal(plain.at(-1), 2);
  return new TextDecoder().decode(plain.slice(0, -1));
}

test("encrypts as the example in RFC 8291 does", async () => {
  const pub = fromBase64Url("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
  const jwk = { kty: "EC", crv: "P-256", x: toBase64Url(pub.slice(1, 33)), y: toBase64Url(pub.slice(33)) };
  const sender = {
    publicKey: await crypto.subtle.importKey("jwk", jwk, ECDH, true, []),
    privateKey: await crypto.subtle.importKey("jwk", { ...jwk, d: "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw" }, ECDH, true, ["deriveBits"]),
  };
  const body = await encrypt(
    new TextEncoder().encode("When I grow up, I want to be a watermelon"),
    fromBase64Url("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"),
    fromBase64Url("BTBZMqHH6r4Tts7J_aSIgg"), sender, fromBase64Url("DGv6ra1nlYgDCS1FRnbzlw"),
  );
  assert.equal(toBase64Url(body), "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN");
});

test("encrypts the older aesgcm exactly as before, byte for byte", async () => {
  // The same fixed sender, phone key, auth and salt as the RFC 8291 example above; the expected body is what the
  // sequential derivation made, so deriving the content key and nonce together cannot change a byte unnoticed.
  const pub = fromBase64Url("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
  const jwk = { kty: "EC", crv: "P-256", x: toBase64Url(pub.slice(1, 33)), y: toBase64Url(pub.slice(33)) };
  const sender = {
    publicKey: await crypto.subtle.importKey("jwk", jwk, ECDH, true, []),
    privateKey: await crypto.subtle.importKey("jwk", { ...jwk, d: "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw" }, ECDH, true, ["deriveBits"]),
  };
  const sealed = await encryptAesgcm(
    new TextEncoder().encode("When I grow up, I want to be a watermelon"),
    fromBase64Url("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"),
    fromBase64Url("BTBZMqHH6r4Tts7J_aSIgg"), sender, fromBase64Url("DGv6ra1nlYgDCS1FRnbzlw"),
  );
  assert.equal(toBase64Url(sealed.body), "4qwOLFm_mNy0vf1A8f3Bm6B5UD15y3aV_xZy14pixUhcPTIoZKHzq5i3dZ6PzqSMxBI_-VDUZ4jW04M");
  assert.equal(toBase64Url(sealed.salt), "DGv6ra1nlYgDCS1FRnbzlw");
  assert.equal(toBase64Url(sealed.sender), "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8");
});

test("the phone gets the event's and the room's ID and nothing else", async () => {
  const response = await post(event(device()));
  assert.deepEqual([response.status, await response.json()], [200, { rejected: [] }]);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].url, TOKEN);
  assert.equal(sent[0].headers.Urgency, "high");
  assert.deepEqual(JSON.parse(await decrypt(sent[0].body)), { event_id: "$event", room_id: "!room:example.org" });
});

test("signs for Google's push server with the key it publishes", async () => {
  await post(event(device()));
  const [, header, claims, signature, key] = /^vapid t=([\w-]+)\.([\w-]+)\.([\w-]+), k=([\w-]+)$/.exec(sent[0].headers.Authorization);
  const decode = (part) => JSON.parse(new TextDecoder().decode(fromBase64Url(part)));
  assert.equal(decode(header).alg, "ES256");
  assert.equal(decode(claims).aud, "https://fcm.googleapis.com");
  assert.equal(decode(claims).sub, "https://example.org");
  const left = decode(claims).exp - Date.now() / 1000;
  assert.ok(left > 3600 && left < 24 * 3600);
  assert.ok(await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, vapid.publicKey, fromBase64Url(signature), new TextEncoder().encode(`${header}.${claims}`)));
  const about = await (await gateway.fetch(new Request(URL_), env)).json();
  assert.deepEqual(about, { unifiedpush: { gateway: "matrix" }, vapid: key });
  assert.equal(key, publicKey(JSON.parse(env.VAPID_KEY)));
  assert.equal(key.length, 87);
});

test("rejects pushers that can't work, and only those", async () => {
  const strangers = ["https://example.org/fcm/send/x", "https://fcm.googleapis.com.example.org/fcm/send/x", "http://fcm.googleapis.com/fcm/send/x", "https://fcm.googleapis.com/fcm/send/../../x", "x"];
  const response = await post(event(device(), ...strangers.map((key) => device(key)), device(`${TOKEN}2`, undefined), device(`${TOKEN}3`, null), device(`${TOKEN}4`, { p256dh: toBase64Url(new Uint8Array(65).fill(4)), auth: toBase64Url(auth) })));
  assert.equal(response.status, 200);
  assert.deepEqual((await response.json()).rejected, [...strangers, `${TOKEN}3`, `${TOKEN}4`]);
  // All are sent at once, so either may go out first.
  assert.deepEqual(sent.map((each) => each.url).sort(), [TOKEN, `${TOKEN}2`]);
});

test("a token Google has dropped is rejected", async () => {
  answer = (url) => new Response(null, { status: url === TOKEN ? 410 : 201 });
  assert.deepEqual(await (await post(event(device(), device(`${TOKEN}2`)))).json(), { rejected: [TOKEN] });
});

test("says why it rejected a pusher, and not whose", async () => {
  answer = () => new Response(null, { status: 410 });
  await post(event(device()));
  await post(event(device("https://example.org/fcm/send/abc_DEF")));
  await post(event(device([TOKEN])));
  await post(event(device(TOKEN, null)));
  // The right length and prefix, but not a point on the curve: only encrypting finds that out.
  await post(event(device(TOKEN, { p256dh: toBase64Url(new Uint8Array(65).fill(4)), auth: toBase64Url(auth) })));
  assert.deepEqual(logged.map((line) => JSON.parse(line)), [
    { message: "push subscription gone", status: 410 },
    { message: "push registration unusable", endpoint: false, keys: true },
    { message: "push registration unusable", endpoint: false, keys: true },
    { message: "push registration unusable", endpoint: true, keys: false },
    { message: "push registration unusable", endpoint: true, keys: false },
  ]);
  for (const line of logged) assert.doesNotMatch(line, /abc_DEF|room|event|example/);
});

test("the homeserver tries again when Google can't take it now", async () => {
  for (const status of [403, 429, 500, 302]) {
    answer = () => new Response(null, { status });
    assert.equal((await post(event(device()))).status, 502);
  }
  answer = () => { throw new TypeError("offline"); };
  assert.equal((await post(event(device()))).status, 502);
  // What is written down says nothing about whose push it was.
  assert.equal(logged.length, 5);
  for (const line of logged) assert.doesNotMatch(line, /abc_DEF|room|event|example/);
});

test("unread counts alone don't wake the phone", async () => {
  const response = await post({ counts: { unread: 0 }, devices: [device()] });
  assert.deepEqual([response.status, await response.json(), sent.length], [200, { rejected: [] }, 0]);
});

test("refuses what isn't a push", async () => {
  const raw = (body) => gateway.fetch(new Request(URL_, { method: "POST", body }), env);
  assert.equal((await raw("{")).status, 400);
  assert.equal((await raw("null")).status, 400);
  assert.equal((await raw(undefined)).status, 400);
  assert.equal((await raw(JSON.stringify({ notification: { devices: [null], x: "x".repeat(70_000) } }))).status, 400);
  assert.equal((await post(event(...Array(21).fill(device())))).status, 400);
  assert.equal((await post({ ...event(device()), event_id: "$".repeat(3000) })).status, 400);
  assert.equal((await gateway.fetch(new Request("https://push.example.org/"), env)).status, 404);
  assert.equal((await gateway.fetch(new Request(URL_, { method: "PUT", body: "{}" }), env)).status, 405);
  assert.equal((await post({ ...event(null) })).status, 200);
  assert.equal(sent.length, 0);
});

test("signs the VAPID token once while it lasts, and afresh for another key or after it", async () => {
  const jwk = JSON.parse(env.VAPID_KEY);
  const now = Date.now();
  const first = await vapidHeader(jwk, "https://fcm.googleapis.com", env.CONTACT, now);
  // ECDSA signatures differ each time, so the same header is the cached one.
  assert.equal(await vapidHeader(jwk, "https://fcm.googleapis.com", env.CONTACT, now + 3600_000), first);
  assert.notEqual(await vapidHeader(jwk, "https://fcm.googleapis.com", env.CONTACT, now + 12 * 3600_000), first);
  const other = await crypto.subtle.generateKey(ECDSA, true, ["sign", "verify"]);
  const otherJwk = await crypto.subtle.exportKey("jwk", other.privateKey);
  assert.notEqual(await vapidHeader(otherJwk, "https://fcm.googleapis.com", env.CONTACT, now), first);
});

test("twenty devices at once on a cold cache sign the VAPID token once, not twenty times", async () => {
  const jwk = JSON.parse(env.VAPID_KEY);
  // An audience no earlier test signed for, so the cache is cold for it. ECDSA signatures differ each time, so
  // twenty identical headers are one signing shared, not twenty that happen to agree.
  const headers = await Promise.all(
    Array.from({ length: 20 }, () => vapidHeader(jwk, "https://cold.example.org", env.CONTACT)),
  );
  assert.equal(new Set(headers).size, 1);
});

test("pushes to Mozilla's and KaiOS's servers, signed for each, and to KaiOS in the older encryption", async () => {
  const mozilla = "https://updates.push.services.mozilla.com/wpush/v2/gAAAAAB_abc-123=";
  const kaios = "https://push.kaiostech.com:8443/wpush/v2/gAAAAAB_abc-123";
  const newer = "https://notification.kaiostech.com:8443/wpush/v1/gAAAAAB_abc-123";
  const response = await post(event(device(mozilla), device(kaios), device(newer)));
  assert.deepEqual(await response.json(), { rejected: [] });
  const audience = (token) => JSON.parse(new TextDecoder().decode(fromBase64Url(token.split(".")[1]))).aud;
  const [first, second, third] = [mozilla, kaios, newer].map((url) => sent.find((one) => one.url === url));
  assert.equal(first.headers["Content-Encoding"], "aes128gcm");
  assert.equal(audience(first.headers.Authorization), "https://updates.push.services.mozilla.com");
  assert.equal(third.headers["Content-Encoding"], "aesgcm");
  assert.equal(second.headers["Content-Encoding"], "aesgcm");
  assert.match(second.headers.Authorization, /^WebPush [\w-]+\.[\w-]+\.[\w-]+$/);
  assert.equal(audience(second.headers.Authorization), "https://push.kaiostech.com:8443");
  assert.match(second.headers["Crypto-Key"], /^dh=[\w-]{87};p256ecdsa=[\w-]{87}$/);

  // What the phone does with it.
  const text = (value) => new TextEncoder().encode(value);
  const salt = fromBase64Url(second.headers.Encryption.slice("salt=".length));
  const sender = fromBase64Url(/dh=([\w-]+)/.exec(second.headers["Crypto-Key"])[1]);
  const shared = new Uint8Array(await crypto.subtle.deriveBits({ name: "ECDH", public: await crypto.subtle.importKey("raw", sender, ECDH, false, []) }, phone.privateKey, 256));
  const secret = await bits(auth, shared, text("Content-Encoding: auth\0"), 32);
  const context = Buffer.concat([text("P-256\0"), new Uint8Array([0, 65]), p256dh, new Uint8Array([0, 65]), sender]);
  const info = (name) => Buffer.concat([text(`Content-Encoding: ${name}\0`), context]);
  const key = await crypto.subtle.importKey("raw", await bits(salt, secret, info("aesgcm"), 16), "AES-GCM", false, ["decrypt"]);
  const plain = new Uint8Array(await crypto.subtle.decrypt({ name: "AES-GCM", iv: await bits(salt, secret, info("nonce"), 12) }, key, second.body));
  assert.deepEqual(JSON.parse(new TextDecoder().decode(plain.slice(2))), { event_id: "$event", room_id: "!room:example.org" });
});

test("pushes nowhere else", async () => {
  const elsewhere = [
    "http://updates.push.services.mozilla.com/wpush/v2/abc",
    "https://updates.push.services.mozilla.com.evil.example/wpush/v2/abc",
    "https://evil.example@updates.push.services.mozilla.com/wpush/v2/abc",
    "https://updates.push.services.mozilla.com:8080/wpush/v2/abc",
    "https://updates.push.services.mozilla.com/wpush/v2/../../admin",
    "https://updates.push.services.mozilla.com/other",
    "https://push.kaiostech.com:8443/wpush/v2/abc?x=1",
    "https://kaiostech.com/wpush/v2/abc",
    "https://127.0.0.1/wpush/v2/abc",
  ];
  for (const url of elsewhere) assert.deepEqual(await (await post(event(device(url)))).json(), { rejected: [url] }, url);
  assert.equal(sent.length, 0);
});

test("lets a web page ask for the key and push to itself", async () => {
  assert.equal((await gateway.fetch(new Request(URL_), env)).headers.get("Access-Control-Allow-Origin"), "*");
  assert.equal((await post(event(device()))).headers.get("Access-Control-Allow-Origin"), "*");
});
