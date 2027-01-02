"use strict";
// New messages and calls while the app is closed.
self.importScripts?.("push-sw.js");
// What other apps share with this one.
self.importScripts?.("share-sw.js");
// KaiOS 4 serves app pages with a CSP whose script-src blocks WebAssembly, which the
// crypto library needs. Add only 'wasm-unsafe-eval' to the app's own page loads.
self.addEventListener("install", () => self.skipWaiting());
self.addEventListener("activate", (e) => e.waitUntil(self.clients.claim()));
// A tap on a message's notification: bring the app forward on that chat, or open it there.
self.addEventListener("notificationclick", (event) => {
  event.notification.close();
  const room = event.notification.data && event.notification.data.room;
  event.waitUntil(self.clients.matchAll({ type: "window", includeUncontrolled: true }).then(async (windows) => {
    if (!windows.length) return self.clients.openWindow("/index.html#room=" + encodeURIComponent(room));
    windows[0].postMessage({ open: room });
    return windows[0].focus();
  }));
});
self.addEventListener("fetch", (event) => {
  if (event.request.mode !== "navigate") return;
  event.respondWith(fetch(event.request).then(async (response) => {
    const policy = response.ok && response.headers.get("Content-Security-Policy");
    if (!policy || policy.includes("'wasm-unsafe-eval'")) return response;
    const headers = new Headers(response.headers);
    headers.set("Content-Security-Policy",
      policy.replace(/(^|[;,])(\s*script-src[^;,]*)/gi, "$1$2 'wasm-unsafe-eval'"));
    headers.delete("Content-Encoding");
    headers.delete("Content-Length");
    return new Response(await response.blob(), { status: response.status, statusText: response.statusText, headers });
  }));
});
