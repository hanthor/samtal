// Which addresses of a message can be opened: `npm test`.
import assert from "node:assert/strict";
import { test } from "node:test";

import { linksOf, openLink } from "../src/links.ts";

test("finds web addresses without the punctuation around them", () => {
  assert.deepEqual(linksOf("See https://example.org/a, and (http://example.com/x_(y))."), [
    "https://example.org/a",
    "http://example.com/x_(y)",
  ]);
  assert.deepEqual(linksOf("https://example.org https://example.org/"), ["https://example.org/"]);
});

test("takes nothing but http and https", () => {
  assert.deepEqual(linksOf("javascript:alert(1) data:text/html,x file:///etc/passwd tel:123 app://x ftp://x.org"), []);
  assert.deepEqual(linksOf("", '<a href="javascript:alert(1)">x</a><a href="app://samtal/">y</a><a href="/relative">z</a>'), []);
});

test("shows where a link really goes", () => {
  assert.deepEqual(linksOf("my bank", '<a href="https://evil.example/?a=1&amp;b=2">my bank</a>'), ["https://evil.example/?a=1&b=2"]);
  // Letters that only look like others come out as what the browser will ask for.
  assert.deepEqual(linksOf("https://exаmple.org/"), ["https://xn--exmple-4nf.org/"]);
});

test("leaves out mentions and what was quoted from the message replied to", () => {
  const html = '<mx-reply><a href="https://matrix.to/#/!r/$e">In reply to</a> <a href="https://old.example">old</a></mx-reply><a href="https://matrix.to/#/@bob:x">Bob</a>';
  assert.deepEqual(linksOf("Bob: hi", html), []);
});

test("asks KaiOS to view it, or opens a window, and neither for another scheme", () => {
  const asked = [];
  globalThis.window = { open: (...all) => asked.push(["window", ...all]) };
  openLink("https://example.org/");
  globalThis.window.WebActivity = class {
    constructor(name, data) {
      asked.push([name, data]);
    }
    start = async () => {};
  };
  openLink("https://example.org/");
  openLink("javascript:alert(1)");
  assert.deepEqual(asked, [
    ["window", "https://example.org/", "_blank", "noopener,noreferrer"],
    ["view", { type: "url", url: "https://example.org/" }],
  ]);
});
