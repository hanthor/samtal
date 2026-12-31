// On the phone, the page must be served through sw.js before encryption can load.
if (location.hostname.endsWith(".localhost") && "serviceWorker" in navigator && !navigator.serviceWorker.controller) {
  navigator.serviceWorker.register("/sw.js").then(() => navigator.serviceWorker.ready).then(() => {
    if (sessionStorage.getItem("sw-reload")) return;
    sessionStorage.setItem("sw-reload", "1");
    location.reload();
  });
}
export {};
