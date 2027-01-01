// Photos and voice messages on their way out: `npm test`.
import assert from "node:assert/strict";
import { test } from "node:test";

import { Outbox, REMEMBERED_MILLIS } from "../src/outbox.ts";
import { mediaContent, VOICE, waveform } from "../src/outgoing.ts";
import { decryptFile, encryptFile } from "../src/rules/files.ts";

const bytes = new Uint8Array([1, 2, 3, 4, 5]);
const photo = { roomId: "!a", text: "Photo", encrypted: true, media: { kind: "image", mimetype: "image/jpeg", size: 5, width: 1, height: 1 } };

function disk() {
  let kept;
  const files = new Map();
  return {
    files,
    read: () => kept ?? [],
    load: async () => (kept ? structuredClone(kept) : undefined),
    save: async (all) => void (kept = structuredClone(all)),
    blobs: {
      put: async (id, data) => void files.set(id, data.slice()),
      get: async (id) => files.get(id),
      delete: async (id) => void files.delete(id),
      ids: async () => [...files.keys()],
    },
  };
}

function server(over = {}) {
  const done = { uploads: [], sent: [] };
  return Object.assign(done, {
    arrived: () => false,
    check: async () => "ok",
    upload: async (one, data) => (done.uploads.push([one.txnId, data]), { file: { url: "mxc://x/1" } }),
    send: async (one) => void done.sent.push(structuredClone(one)),
    transient: (error) => error.name === "ConnectionError",
    ...over,
  });
}
const offline = () => Object.assign(new Error("offline"), { name: "ConnectionError" });
const until = async (test) => {
  for (let i = 0; !test(); i++) {
    assert.ok(i < 500, "never happened");
    await new Promise((resolve) => setTimeout(resolve, 1));
  }
};

test("an encrypted file opens again, and what is uploaded isn't the picture", async () => {
  const plain = crypto.getRandomValues(new Uint8Array(5000));
  const { data, file } = await encryptFile(plain);
  assert.notDeepEqual(data, plain);
  assert.equal(file.v, "v2");
  assert.equal(file.key.alg, "A256CTR");
  assert.ok(!file.iv.includes("=") && !file.hashes.sha256.includes("="));
  assert.deepEqual(await decryptFile(data, file), plain);
});

test("a photo is uploaded once, sent once, and its file is taken off the phone", async () => {
  const kept = disk();
  const box = new Outbox(kept);
  await box.add(photo, bytes);
  assert.equal(kept.files.size, 1);
  const ready = server();
  await box.flush(ready);
  await until(() => !box.items().length);
  await until(() => !kept.files.size);
  assert.equal(ready.uploads.length, 1);
  assert.deepEqual(ready.uploads[0][1], bytes);
  assert.equal(ready.sent.length, 1);
  assert.equal(ready.sent[0].uploaded.file.url, "mxc://x/1");
});

test("survives a restart before and after its upload, under one transaction ID", async () => {
  const kept = disk();
  const box = new Outbox(kept);
  await box.add(photo, bytes);
  const failing = server({ upload: async () => { throw offline(); } });
  await box.flush(failing);
  await until(() => box.progress(box.items()[0].txnId) === undefined);
  assert.equal(box.items()[0].failed, undefined);
  // Restarted: the upload works, and then the app is killed while the send is out.
  const ids = [];
  const dying = server({ send: (one) => (ids.push(one.txnId), new Promise(() => {})) });
  void new Outbox(kept).flush(dying);
  await until(() => ids.length);
  assert.equal(dying.uploads.length, 1);
  const after = server();
  await new Outbox(kept).flush(after);
  await until(() => after.sent.length);
  assert.equal(after.uploads.length, 0, "uploaded again");
  assert.equal(after.sent[0].txnId, ids[0]);
});

test("can be cancelled while uploading, and nothing is sent", async () => {
  const kept = disk();
  const box = new Outbox(kept);
  await box.add(photo, bytes);
  let signal, report, finish;
  const slow = server({
    upload: (_one, _data, abort, progress) =>
      new Promise((resolve) => ((signal = abort.signal), (report = progress), (finish = resolve))),
  });
  await box.flush(slow);
  await until(() => signal);
  const { txnId } = box.items()[0];
  report(0.45);
  assert.equal(box.progress(txnId), 40);
  assert.equal(box.cancel(txnId), true);
  assert.equal(signal.aborted, true);
  finish({ url: "mxc://x/late" });
  await until(() => !kept.files.size);
  assert.equal(slow.sent.length, 0);
  assert.equal(kept.read().length, 0);
});

test("a slow upload holds up its own chat only, and that one stays in order", async () => {
  const box = new Outbox(disk());
  await box.add(photo, bytes);
  await box.add({ roomId: "!a", text: "after the photo" });
  await box.add({ roomId: "!b", text: "elsewhere" });
  let finish;
  const slow = server({ upload: () => new Promise((resolve) => (finish = resolve)) });
  await box.flush(slow);
  await until(() => finish && slow.sent.length);
  assert.deepEqual(slow.sent.map((one) => one.text), ["elsewhere"]);
  finish({ url: "mxc://x/1" });
  await until(() => slow.sent.length === 3);
  assert.deepEqual(slow.sent.map((one) => one.text), ["elsewhere", "Photo", "after the photo"]);
});

test("a file uploaded in the clear is uploaded again once the chat is encrypted", async () => {
  const kept = disk();
  const box = new Outbox(kept);
  await box.add({ ...photo, encrypted: false }, bytes);
  await box.flush(server({ upload: async () => ({ url: "mxc://x/clear" }), send: async () => { throw offline(); } }));
  await until(() => box.items()[0].dispatched);
  const later = server({ stale: (one) => !one.uploaded.file });
  await box.flush(later);
  await until(() => later.sent.length);
  assert.equal(later.sent[0].uploaded.url, undefined);
  assert.ok(later.sent[0].uploaded.file);
});

test("is not uploaded where it may not be sent, or when its file is gone", async () => {
  const box = new Outbox(disk());
  await box.add(photo, bytes);
  const refused = server({ check: async () => "Not sent in the clear." });
  await box.flush(refused);
  await until(() => box.items()[0].failed);
  assert.equal(refused.uploads.length, 0);
  const kept = disk();
  const other = new Outbox(kept);
  await other.add(photo, bytes);
  kept.files.clear();
  await other.flush(server());
  await until(() => other.items()[0].failed);
});

test("queues nothing when the file can't be kept, and clears files nothing refers to", async () => {
  const kept = disk();
  kept.blobs.put = async () => { throw new Error("full"); };
  const box = new Outbox(kept);
  await assert.rejects(box.add(photo, bytes), /full/);
  assert.equal(box.items().length, 0);
  const swept = disk();
  await swept.save([]);
  swept.files.set("orphan", bytes);
  await new Outbox(swept).loaded;
  await until(() => !swept.files.size);
});

test("is sent as the specification and Samtal for Android have it", () => {
  const image = mediaContent({ ...photo, uploaded: { url: "mxc://x/1" } });
  assert.deepEqual([image.msgtype, image.url, image.file, image.info.mimetype, image.info.w], ["m.image", "mxc://x/1", undefined, "image/jpeg", 1]);
  const media = { kind: "voice", mimetype: "audio/ogg", size: 9, duration: 2500, waveform: [0, 512, 1024] };
  const voice = mediaContent({ ...photo, media, uploaded: { file: { url: "mxc://x/2" } } });
  assert.deepEqual([voice.msgtype, voice.body, voice.url, voice.file.url], ["m.audio", "Voice message.ogg", undefined, "mxc://x/2"]);
  assert.deepEqual(voice["org.matrix.msc1767.audio"], { duration: 2500, waveform: [0, 512, 1024] });
  assert.deepEqual(voice[VOICE], {});
  assert.equal(voice.info.duration, 2500);
  assert.ok(REMEMBERED_MILLIS > 0);
});

test("a waveform has at most a hundred steps, each the loudest it covers, from 0 to 1024", () => {
  assert.deepEqual(waveform([]), []);
  assert.deepEqual(waveform([0, 0.5, 2]), [0, 512, 1024]);
  const long = waveform(Array.from({ length: 3000 }, (_, i) => (i === 31 ? 1 : 0.25)));
  assert.equal(long.length, 100);
  assert.deepEqual(long.slice(0, 3), [256, 1024, 256]);
});
