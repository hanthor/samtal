// Drafts across launches: `npm test`.
import assert from "node:assert/strict";
import { test } from "node:test";

import { Drafts } from "../src/drafts.ts";

function disk(start) {
  let kept = start;
  return { read: () => kept, load: async () => kept && structuredClone(kept), save: async (all) => void (kept = structuredClone(all)) };
}

test("a draft outlives the app, and one that is cleared or empty doesn't", async () => {
  const kept = disk();
  const first = new Drafts();
  await first.open(kept);
  first.set("!a", "half a");
  first.set("!a", "half a thought");
  first.set("!b", "to go");
  first.set("!c", "   ");
  first.delete("!b");
  await first.flush();
  const next = new Drafts();
  await next.open(kept);
  assert.equal(next.get("!a"), "half a thought");
  assert.ok(next.of("!a").at > 0);
  assert.equal(next.get("!b"), undefined);
  assert.equal(next.get("!c"), undefined);
  next.set("!a", "");
  await next.flush();
  assert.deepEqual(kept.read(), []);
});

test("what is typed or cleared before the kept ones are read wins over them", async () => {
  const kept = disk([["!a", { text: "old", at: 1 }], ["!b", { text: "sent since", at: 1 }], ["!c", { text: "stays", at: 1 }]]);
  const drafts = new Drafts();
  const loading = drafts.open(kept);
  drafts.set("!a", "new");
  drafts.delete("!b");
  await loading;
  assert.deepEqual([drafts.get("!a"), drafts.get("!b"), drafts.get("!c")], ["new", undefined, "stays"]);
  await drafts.flush();
  assert.deepEqual(kept.read().map(([id]) => id).sort(), ["!a", "!c"]);
});

test("is written a moment after typing, without being asked", async () => {
  const kept = disk();
  const drafts = new Drafts();
  await drafts.open(kept);
  drafts.set("!a", "typed");
  assert.equal(kept.read(), undefined);
  await new Promise((resolve) => setTimeout(resolve, 700));
  assert.equal(kept.read()[0][1].text, "typed");
});
