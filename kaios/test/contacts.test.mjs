// The phone's own contacts, with a made-up KaiOS contacts service around the app's code: `npm test`.
import assert from "node:assert/strict";
import { after, test } from "node:test";
import { createServer } from "vite";

const server = await createServer({ root: new URL("..", import.meta.url).pathname, server: { middlewareMode: true, hmr: false }, appType: "custom" });
after(() => server.close());

const CONTACTS = [
  { name: "Maya Chen", tel: [{ value: "+1 202-555-0143" }], email: [] },
  { name: "Sam", tel: [{ value: "0612345678" }], email: [{ value: "Sam@Example.org" }] },
  { name: "  ", tel: [{ value: "+12025550177" }] },
];
const maya = "@sh-imessage_12025550143:beeper.local";
const sam = "@sh-imessage_sam=40example.org:beeper.local";

function phone({ refuse = false } = {}) {
  const loaded = [];
  let released = false;
  let batches = [CONTACTS.slice(0, 2), CONTACTS.slice(2)];
  globalThis.window = globalThis;
  Object.defineProperty(globalThis, "navigator", { configurable: true, value: { b2g: { externalapi: { getToken: async () => "token" } } } });
  globalThis.document = {
    createElement: () => ({}),
    head: { append: (script) => (loaded.push(script.src), setTimeout(script.onload)) },
  };
  globalThis.lib_session = { Session: class { open(_kind, _host, _token, on) { setTimeout(on.onsessionconnected); } } };
  globalThis.lib_contacts = {
    SortOption: { NAME: 2 },
    Order: { ASCENDING: 0 },
    ContactsManager: {
      get: async () => {
        if (refuse) throw new Error("MissingPermission");
        return {
          getCount: async () => CONTACTS.length,
          getAll: async () => ({ next: async () => batches.shift() ?? Promise.reject(new Error("end")), release: () => (released = true) }),
        };
      },
    },
  };
  return { loaded, released: () => released };
}

const settle = () => new Promise((resolve) => setTimeout(resolve, 50));
const fresh = async () => {
  server.moduleGraph.invalidateAll();
  return server.ssrLoadModule("/src/contacts.ts");
};

test("nothing is asked of the phone until someone on iMessage is shown", async () => {
  const service = phone();
  const { contactName } = await fresh();
  assert.equal(contactName("@maya:example.org"), undefined);
  await settle();
  assert.deepEqual(service.loaded, []);
});

test("people go by the phone's contacts, by international number or email address", async () => {
  const service = phone();
  const { contactName } = await fresh();
  assert.equal(contactName(maya), undefined);
  await settle();
  assert.equal(contactName(maya), "Maya Chen");
  assert.equal(contactName(sam), "Sam");
  assert.equal(contactName("@sh-imessage_12025550177:beeper.local"), undefined);
  assert.deepEqual(service.loaded.map((src) => src.replace("http://127.0.0.1/api/v1/", "")), [
    "shared/core.js",
    "shared/session.js",
    "contacts/service.js",
  ]);
  assert.ok(service.released());
});

test("a phone that refuses is left alone", async () => {
  phone({ refuse: true });
  const { contactName } = await fresh();
  contactName(maya);
  await settle();
  assert.equal(contactName(maya), undefined);
});

test("a reply's old plain-text quote is taken off", async () => {
  const { withoutReplyFallback } = await server.ssrLoadModule("/src/rules/features.ts");
  assert.equal(withoutReplyFallback("> <@a:b> one\n> two\n\nYes"), "Yes");
  assert.equal(withoutReplyFallback("> quoting by hand\nYes"), "> quoting by hand\nYes");
});
