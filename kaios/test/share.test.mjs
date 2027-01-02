// What another app shares, from the worker to the page: `npm test`.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { beforeEach, test } from "node:test";
import { runInNewContext } from "node:vm";

const source = readFileSync(new URL("../public/share-sw.js", import.meta.url), "utf8");
const stores = new Map();
const caches = {
  has: async (name) => stores.has(name),
  delete: async (name) => stores.delete(name),
  open: async (name) => {
    const held = stores.get(name) ?? stores.set(name, new Map()).get(name);
    return {
      match: async (key) => held.get(key)?.clone(),
      put: async (key, response) => void held.set(key, response),
    };
  },
};
globalThis.caches = caches;
globalThis.location = new URL("http://samtal.localhost/index.html");
const { takeShared } = await import("../src/share.ts");

let handlers, open, opened, posted;
beforeEach(() => {
  stores.clear();
  handlers = {};
  open = [];
  opened = [];
  posted = [];
  const self = {
    registration: { scope: "http://samtal.localhost/" },
    clients: { matchAll: async () => open, openWindow: async (url) => void opened.push(url) },
    addEventListener: (name, run) => (handlers[name] = run),
  };
  runInNewContext(source, { self, caches, Response, URL, Blob, Date });
});

async function share(data, name = "share") {
  let work;
  handlers.systemmessage({ name, data: { webActivityRequestHandler: () => ({ source: { name: "share", data } }) }, waitUntil: (p) => (work = p) });
  await work;
}
const photo = () => new Blob([new Uint8Array([1, 2, 3])], { type: "image/jpeg" });

test("a shared photo opens the app, which takes it once", async () => {
  await share({ type: "image/*", number: 1, blobs: [photo()] });
  assert.deepEqual(opened, ["./index.html#share"]);
  const got = await takeShared();
  assert.equal(got.files.length, 1);
  assert.equal(got.files[0].type, "image/jpeg");
  assert.equal(got.files[0].size, 3);
  assert.equal(await takeShared(), undefined);
  assert.equal(stores.size, 0);
});

test("an app that is open is brought forward and told, not opened twice", async () => {
  let focused = 0;
  open = [{ postMessage: (one) => posted.push({ ...one }), focus: async () => focused++ }];
  await share({ type: "url", url: "https://example.org/" });
  assert.deepEqual([posted, focused, opened], [[{ share: true }], 1, []]);
  assert.deepEqual(await takeShared(), { files: [], text: "https://example.org/" });
});

test("takes photos and words only, and forgets what has lain too long", async () => {
  await share({ type: "video/mp4", blobs: [new Blob(["x"], { type: "video/mp4" })] });
  assert.deepEqual([opened.length, stores.size], [0, 0]);
  await share({ blobs: [photo()] });
  assert.equal(await takeShared(Date.now() + 11 * 60 * 1000), undefined);
  assert.equal(stores.size, 0);
});
