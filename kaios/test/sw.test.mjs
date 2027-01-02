// public/push-sw.js with a made-up KaiOS around it: `npm test`.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { beforeEach, test } from "node:test";
import { runInNewContext } from "node:vm";

const source = readFileSync(new URL("../public/push-sw.js", import.meta.url), "utf8");
const ROOM = "!dm:example.org";
let handlers, shown, open, alarms, opened, asked, stored, server, subscription, subscribed;

beforeEach(() => {
  handlers = {};
  shown = [];
  open = [];
  alarms = [];
  opened = [];
  asked = [];
  subscribed = [];
  subscription = {};
  stored = new Map();
  server = {};
  const self = {
    registration: {
      scope: "http://samtal.localhost/",
      showNotification: async (title, options) => void shown.push({ title, ...options }),
      getNotifications: async ({ tag }) => shown.filter((one) => one.tag === tag),
      pushManager: {
        getSubscription: async () => subscription,
        subscribe: async (options) => (subscribed.push(options), { toJSON: () => ({ endpoint: "https://new.example/x", keys: { p256dh: "p", auth: "a" } }) }),
      },
    },
    clients: {
      matchAll: async () => open,
      openWindow: async (url, options) => void opened.push([url, options?.disposition]),
    },
    navigator: { b2g: { alarmManager: { add: async (alarm) => void alarms.push(alarm) } } },
    addEventListener: (name, run) => (handlers[name] = run),
  };
  const caches = {
    open: async () => ({
      match: async (key) => (stored.has(key) ? new Response(stored.get(key)) : undefined),
      put: async (key, response) => void stored.set(key, await response.text()),
    }),
  };
  const fetch = async (url, init) => {
    asked.push({ url, ...init });
    if (url.endsWith("/pushers/set")) return Response.json({});
    const found = Object.entries(server).find(([end]) => decodeURIComponent(url).endsWith(end));
    return found ? Response.json(found[1]) : new Response(null, { status: 404 });
  };
  runInNewContext(source, { self, caches, fetch, Response, URL, AbortSignal, Date });
  keepContext();
});

function keepContext(extra = {}) {
  stored.set("http://samtal.localhost/__push_context", JSON.stringify({
    baseUrl: "https://hs.example", accessToken: "token", userId: "@me:example.org", vapid: "key",
    rooms: { [ROOM]: { name: "Bob", direct: true }, "!muted:example.org": { name: "Noise", quiet: true }, "!group:example.org": { name: "Hikers" } },
    ...extra,
  }));
}

async function dispatch(name, event) {
  let work;
  handlers[name]({ ...event, waitUntil: (promise) => (work = promise) });
  await work;
}
const push = (roomId = ROOM, eventId = "$e") => dispatch("push", { data: { json: () => ({ room_id: roomId, event_id: eventId }) } });
const message = (type = "m.room.encrypted", more = {}) => ({ type, sender: "@bob:example.org", origin_server_ts: Date.now(), content: {}, ...more });

test("a closed app's notification names the chat and says nothing of the message", async () => {
  server[`${ROOM}/event/$e`] = message("m.room.message", { content: { body: "secret words" } });
  await push();
  assert.equal(shown.length, 1);
  assert.deepEqual([shown[0].title, shown[0].body, shown[0].tag], ["Bob", "New message", ROOM]);
  assert.ok(!JSON.stringify(shown).includes("secret"));
  assert.equal(alarms.length, 0);
});

test("shows something without the account's details, and with a push it can't read", async () => {
  stored.clear();
  await push();
  await dispatch("push", { data: null });
  assert.deepEqual(shown.map((one) => [one.title, one.body]), [["Samtal", "New message"], ["Samtal", "New message"]]);
  assert.equal(asked.length, 0);
});

test("stays out of the way of the app on screen, and of a muted chat", async () => {
  open = [{ visibilityState: "visible" }];
  await push();
  open = [];
  await push("!muted:example.org");
  assert.equal(shown.length, 0);
});

test("leaves a living page's notification alone", async () => {
  open = [{ visibilityState: "hidden" }];
  shown.push({ title: "Bob", body: "the message itself", tag: ROOM });
  await push();
  assert.equal(shown.length, 1);
});

test("rings for a call in an encrypted chat with one person, and asks to be brought forward", async () => {
  server[`${ROOM}/event/$e`] = message();
  server[`${ROOM}/state`] = [message("org.matrix.msc3401.call.member", { content: { application: "m.call" } })];
  await push();
  assert.deepEqual([shown[0].title, shown[0].body, shown[0].requireInteraction, shown[0].data.call], ["Incoming call", "Bob", true, true]);
  assert.equal(alarms[0].data.type, "samtal.ring");

  await dispatch("systemmessage", { name: "alarm", data: { json: () => ({ data: alarms[0].data }) } });
  assert.deepEqual(opened, [["./index.html#room=" + encodeURIComponent(ROOM), "attention"]]);
  let focused = false;
  open = [{ focus: async () => (focused = true) }];
  await dispatch("systemmessage", { name: "alarm", data: { json: () => ({ data: alarms[0].data }) } });
  assert.ok(focused);
  assert.equal(opened.length, 1);
});

test("doesn't ring again over the notification of a living page", async () => {
  open = [{ visibilityState: "hidden" }];
  shown.push({ title: "Bob", body: "Incoming voice call", tag: "call:" + ROOM });
  server["/event/$e"] = message("m.call.invite");
  await push();
  assert.equal(shown.length, 1);
  assert.equal(alarms.length, 1);
});

test("rings for an unencrypted call, muted chat or not", async () => {
  server["/event/$e"] = message("m.call.invite");
  await push("!muted:example.org");
  assert.equal(shown[0].title, "Incoming call");
});

test("doesn't ring for an old call, one's own, a left one, or in a group's encrypted chat", async () => {
  const member = (more) => [message("org.matrix.msc3401.call.member", { content: { application: "m.call" }, ...more })];
  for (const [event, state, room] of [
    [message("m.call.invite", { origin_server_ts: Date.now() - 3600_000 }), [], ROOM],
    [message(), member({ sender: "@me:example.org" }), ROOM],
    [message(), member({ content: {} }), ROOM],
    [message(), member({ origin_server_ts: Date.now() - 3600_000 }), ROOM],
    [message(), member(), "!group:example.org"],
  ]) {
    shown.length = 0;
    server = { "/event/$e": event, "/state": state };
    await push(room);
    assert.equal(shown[0].body, "New message");
  }
  assert.equal(alarms.length, 0);
});

test("counts pushes for the check screen", async () => {
  await push("!samtal-push-check", "$samtal-push-check");
  await push();
  assert.equal(JSON.parse(stored.get("http://samtal.localhost/__push_state")).count, 2);
  assert.equal(shown[0].title, "Push check");
});

test("subscribes again after the subscription is lost, and tells the homeserver", async () => {
  keepContext({ pusher: { app_id: "a", pushkey: "https://old.example/x", data: { url: "https://gw.example", format: "event_id_only" } } });
  await dispatch("activate", {});
  assert.equal(subscribed.length, 0);
  subscription = null;
  await dispatch("pushsubscriptionchange", {});
  assert.equal(subscribed[0].applicationServerKey, "key");
  const set = JSON.parse(asked.at(-1).body);
  assert.deepEqual([set.pushkey, set.data.format, set.data.default_payload], ["https://new.example/x", "event_id_only", { p256dh: "p", auth: "a" }]);
});

test("a chat that alerted within 30 s only has its text changed", async () => {
  server["/event/$e"] = message("m.room.message");
  await push();
  await push();
  await push("!group:example.org");
  assert.deepEqual(shown.map((one) => [one.title, one.renotify, one.silent]), [
    ["Bob", true, false],
    ["Bob", false, true],
    ["Hikers", true, false],
  ]);
  stored.set("http://samtal.localhost/__alerted", JSON.stringify({ [ROOM]: Date.now() - 31_000 }));
  await push();
  assert.deepEqual([shown[3].renotify, shown[3].silent], [true, false]);
});

test("a push tells a page that is alive to try its connection now, hidden or not", async () => {
  const told = [];
  const page = (visibilityState) => ({ visibilityState, postMessage: (one) => told.push([visibilityState, one.retry]) });
  for (const state of ["hidden", "visible"]) {
    open = [page(state)];
    await push();
  }
  assert.deepEqual(told, [["hidden", true], ["visible", true]]);
  assert.equal(alarms.length, 0);
});
