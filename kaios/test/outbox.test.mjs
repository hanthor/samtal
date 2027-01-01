// The outbox's rules and the snapshot's merging (`npm test`).
import assert from "node:assert/strict";
import { test } from "node:test";

import { Outbox, REMEMBERED_MILLIS, UNSURE } from "../src/outbox.ts";
import { peek } from "../src/peek.ts";
import { merge } from "../src/snapshot.ts";

/** What survives a restart. */
function disk() {
  let kept;
  return { load: async () => kept && structuredClone(kept), save: async (all) => void (kept = structuredClone(all)), read: () => kept ?? [] };
}

function server(extra = {}) {
  const sent = [];
  return { sent, check: async () => "ok", arrived: () => false, send: async (one) => void sent.push(one), transient: (e) => e.name === "ConnectionError", ...extra };
}

const offline = () => Object.assign(new Error("offline"), { name: "ConnectionError" });
const write = (box, text, more = {}) => box.add({ roomId: "!a", text, ...more });

test("keeps a message until the account is ready, then sends it once", async () => {
  const kept = disk();
  const box = new Outbox(kept);
  await write(box, "hello");
  await box.flush(server({ check: async () => "wait" }));
  assert.equal(kept.read().length, 1);
  const ready = server();
  await Promise.all([box.flush(ready), box.flush(ready)]);
  await box.flush(ready);
  assert.deepEqual(ready.sent.map((one) => one.text), ["hello"]);
  assert.equal(kept.read().length, 0);
});

test("keeps its transaction ID across a restart that came between sending and hearing of it", async () => {
  const kept = disk();
  const box = new Outbox(kept);
  await write(box, "once");
  const ids = [];
  // The app is killed while the request is out.
  void box.flush(server({ send: (one) => (ids.push(one.txnId), new Promise(() => {})) }));
  while (!ids.length) await new Promise((resolve) => setTimeout(resolve));
  assert.ok(kept.read()[0].dispatched, "not written down before it left");
  const after = server();
  await new Outbox(kept).flush(after);
  assert.equal(after.sent[0].txnId, ids[0]);
});

test("doesn't send what the server already has", async () => {
  const box = new Outbox(disk());
  await write(box, "there");
  const ready = server({ arrived: () => true });
  await box.flush(ready);
  assert.equal(ready.sent.length, 0);
  assert.equal(box.items().length, 0);
});

test("asks rather than sends again when the server may have forgotten the ID", async () => {
  let time = 1000;
  const kept = disk();
  const box = new Outbox(kept, () => time);
  await write(box, "maybe");
  await box.flush(server({ send: async () => { throw offline(); } }));
  time += REMEMBERED_MILLIS + 1;
  const later = server();
  await new Outbox(kept, () => time).flush(later);
  await new Promise((resolve) => setTimeout(resolve));
  assert.equal(later.sent.length, 0);
  assert.equal(kept.read()[0].failed, UNSURE);
});

test("keeps order in a chat, and doesn't hold up other chats", async () => {
  const box = new Outbox(disk());
  await write(box, "one");
  await write(box, "two");
  await box.add({ roomId: "!b", text: "elsewhere" });
  const ready = server({ send: async (one) => { if (one.text === "one") throw offline(); ready.sent.push(one); } });
  await box.flush(ready);
  assert.deepEqual(ready.sent.map((one) => one.text), ["elsewhere"]);
});

test("stops on a refusal until asked again, and can be cancelled except while on its way", async () => {
  const box = new Outbox(disk());
  await write(box, "no");
  await box.flush(server({ check: async () => "Not allowed." }));
  assert.equal(box.items()[0].failed, "Not allowed.");
  const ready = server();
  await box.flush(ready);
  assert.equal(ready.sent.length, 0);
  box.retry(box.items()[0].txnId);
  let release;
  const slow = server({ send: () => new Promise((resolve) => (release = resolve)) });
  const flushing = box.flush(slow);
  while (!release) await new Promise((resolve) => setTimeout(resolve));
  assert.equal(box.cancel(box.items()[0].txnId), false);
  release();
  await flushing;
  await write(box, "never");
  assert.equal(box.cancel(box.items()[0].txnId), true);
  await box.flush(ready);
  assert.equal(ready.sent.length, 0);
});

const msg = (id, more = {}) => ({ id, ts: 0, mine: false, sender: "@b", who: "B", text: id, ...more });
const ids = (all) => all.map((one) => one.id);

test("a launch's few messages join on to what was saved, without bringing back deleted ones", () => {
  const before = [msg("a"), msg("b"), msg("c")];
  assert.deepEqual(ids(merge(before, [msg("c"), msg("d")])), ["a", "b", "c", "d"]);
  assert.deepEqual(ids(merge(before, [msg("c")], new Set(["a"]))), ["b", "c"]);
  // With a gap, the old ones don't belong in front.
  assert.deepEqual(ids(merge(before, [msg("x")])), ["x"]);
  assert.equal(merge([msg("a", { text: "read" })], [msg("a", { text: "Decrypting…", waiting: true })])[0].text, "read");
  assert.equal(merge([], Array.from({ length: 30 }, (_, i) => msg(`m${i}`))).length, 20);
});

test("what arrived is placed in its chat, and what was deleted meanwhile is taken out", async () => {
  const session = { baseUrl: "https://hs.example", accessToken: "t", userId: "@me:x" };
  const chat = (id, more = {}) => ({ id, title: id, about: "", encrypted: false, messages: [], ...more });
  const snapshot = { userId: "@me:x", since: "s1", chats: [chat("!pin", { pinned: true }), chat("!a", { messages: [msg("$old")] }), chat("!b")] };
  const event = (event_id, content, type = "m.room.message") => ({ event_id, type, sender: "@b:x", origin_server_ts: 5, content });
  const real = globalThis.fetch;
  globalThis.fetch = async () =>
    Response.json({
      rooms: {
        join: {
          "!a": { timeline: { events: [event("$r", { redacts: "$old" }, "m.room.redaction")] } },
          "!b": { timeline: { events: [event("$new", { msgtype: "m.text", body: "hi" }), event("$e", { algorithm: "x" }, "m.room.encrypted")] } },
        },
      },
    });
  try {
    const sealed = await peek(session, snapshot, () => {});
    assert.deepEqual(ids(sealed.map((one) => ({ id: one.event_id }))), ["$e"]);
    assert.deepEqual(ids(snapshot.chats), ["!pin", "!b", "!a"]);
    assert.deepEqual(ids(snapshot.chats[2].messages), []);
    assert.deepEqual(snapshot.chats[1].messages.map((one) => one.text), ["hi", "New message, opening…"]);
    assert.equal(snapshot.chats[1].unread, 2);
  } finally {
    globalThis.fetch = real;
  }
});
