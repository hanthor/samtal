// On the phone, the page must be served through sw.js before encryption can load.
if (location.hostname.endsWith(".localhost") && "serviceWorker" in navigator && !navigator.serviceWorker.controller) {
  navigator.serviceWorker.register("/sw.js").then(() => navigator.serviceWorker.ready).then(() => {
    if (sessionStorage.getItem("sw-reload")) return;
    sessionStorage.setItem("sw-reload", "1");
    location.reload();
  });
}
// KaiOS hands what another app shares only to a worker that asked for it.
if (location.hostname.endsWith(".localhost") && "serviceWorker" in navigator) {
  void navigator.serviceWorker.ready
    .then((worker) => (worker as { systemMessageManager?: { subscribe(name: string): Promise<void> } }).systemMessageManager?.subscribe("share"))
    .catch(() => {});
}
export {};
