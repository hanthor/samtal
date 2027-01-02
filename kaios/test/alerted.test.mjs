// When a chat may sound again: `npm test`.
import assert from "node:assert/strict";
import { test } from "node:test";

const stored = new Map();
globalThis.location = new URL("http://samtal.localhost/index.html");
globalThis.caches = {
  open: async () => ({
    match: async (key) => (stored.has(key) ? new Response(stored.get(key)) : undefined),
    put: async (key, response) => void stored.set(key, await response.text()),
  }),
};
const { mayAlert, QUIET_MILLIS } = await import("../src/alerted.ts");

test("a chat sounds once in 30 s, counted from the sound, whoever made it", async () => {
  assert.equal(QUIET_MILLIS, 30_000);
  assert.deepEqual(await Promise.all([mayAlert("!a", 1000), mayAlert("!a", 1000)]), [true, false]);
  assert.equal(await mayAlert("!a", 30_000), false);
  assert.equal(await mayAlert("!a", 31_000), true);
  assert.equal(await mayAlert("!b", 31_000), true);
  // The push worker alerted for it.
  stored.set("http://samtal.localhost/__alerted", JSON.stringify({ "!c": 100_000 }));
  assert.equal(await mayAlert("!c", 110_000), false);
  assert.equal(await mayAlert("!c", 130_000), true);
});
