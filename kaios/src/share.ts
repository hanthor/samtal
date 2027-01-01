// What the worker was handed by another app (public/share-sw.js). No SDK here.

export interface Shared {
  files: Blob[];
  text: string;
}

const CACHE = "samtal.share";
/** What was shared longer ago than this is forgotten, not sprung on someone later. */
const FRESH_MILLIS = 10 * 60 * 1000;

let taking: Promise<unknown> = Promise.resolve();

async function take(now: number): Promise<Shared | undefined> {
  if (!(await caches.has(CACHE))) return;
  const cache = await caches.open(CACHE);
  const at = (name: string) => new URL(name, location.href).href;
  const about = await (await cache.match(at("__share")))?.json();
  const files: Blob[] = [];
  for (let i = 0; i < (about?.count ?? 0); i++) {
    const file = await cache.match(at(`__share/${i}`));
    if (file) files.push(await file.blob());
  }
  // Taken once; the picture doesn't stay here.
  await caches.delete(CACHE);
  return about && now - about.at < FRESH_MILLIS ? { files, text: String(about.text ?? "") } : undefined;
}

export function takeShared(now = Date.now()): Promise<Shared | undefined> {
  const next = taking.then(() => take(now)).catch(() => undefined);
  taking = next;
  return next;
}
