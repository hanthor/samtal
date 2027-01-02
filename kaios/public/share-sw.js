"use strict";
// What another app shares with Samtal (the gallery's "Share", a browser's): KaiOS hands it to this worker, which
// leaves it in Cache Storage for the page and brings the app forward. The page takes it out at once (src/share.ts);
// nothing is sent from here.

const SHARE_CACHE = "samtal.share";
const MOST_SHARED = 10;

async function keepShare(data) {
  const blobs = Array.isArray(data.blobs) ? data.blobs : data.blob ? [data.blob] : [];
  const files = blobs.filter((one) => one instanceof Blob && (one.type || data.type || "").startsWith("image/")).slice(0, MOST_SHARED);
  const text = [data.url, data.text, ...blobs].find((one) => typeof one === "string" && one) ?? "";
  if (!files.length && !text) return false;
  await caches.delete(SHARE_CACHE);
  const cache = await caches.open(SHARE_CACHE);
  const at = (name) => new URL(name, self.registration.scope).href;
  for (const [i, file] of files.entries()) {
    await cache.put(at("__share/" + i), new Response(file, { headers: { "Content-Type": file.type || data.type } }));
  }
  await cache.put(at("__share"), new Response(JSON.stringify({ at: Date.now(), count: files.length, text })));
  return true;
}

async function bringApp() {
  const open = await self.clients.matchAll({ type: "window", includeUncontrolled: true });
  if (!open.length) return self.clients.openWindow("./index.html#share");
  // One window only: a second would have an outbox of its own.
  open[0].postMessage({ share: true });
  return open[0].focus().catch(() => {});
}

self.addEventListener("systemmessage", (event) => {
  // KaiOS 3 and later name the message after the activity; its data hands out the request.
  if (event.name !== "share" && event.name !== "activity") return;
  const source = event.data?.webActivityRequestHandler?.().source ?? event.data?.source ?? event.data;
  if (!source?.data || (source.name && source.name !== "share")) return;
  event.waitUntil(keepShare(source.data).then((kept) => (kept ? bringApp() : undefined)));
});
