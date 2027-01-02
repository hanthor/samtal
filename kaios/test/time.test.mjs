// The kept time formatter gives the same answers as the fresh one toLocaleTimeString made for
// every message: npm test (Node strips the types from the app's own rules/time.ts, as the spec
// adapter already relies on).
import assert from "node:assert/strict";
import { test } from "node:test";

import { clockTime, dateShort, weekdayShort } from "../src/rules/time.ts";

// Midnights, a leap day, both DST turns, a year boundary: the phone's zone and language decide
// the answers, and both sides are asked in them, so this holds wherever it runs.
const AT = [0, 951_782_400_000, 1_767_225_600_000, 1_772_953_200_000, 1_793_512_800_000, 1_798_761_600_000];

test("clockTime matches a fresh toLocaleTimeString", () => {
  for (let round = 0; round < 2; round++) {
    for (const at of AT) {
      assert.equal(
        clockTime(at),
        new Date(at).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }),
        String(at),
      );
      assert.equal(weekdayShort(at), new Date(at).toLocaleDateString([], { weekday: "short" }), String(at));
      assert.equal(dateShort(at), new Date(at).toLocaleDateString([], { month: "short", day: "numeric" }), String(at));
    }
  }
});
