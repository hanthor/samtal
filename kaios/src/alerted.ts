// A chat that has just made a sound doesn't make another: its notification's text is changed and no more. When each
// last did is kept in Cache Storage, which the push worker reads and writes too (public/push-sw.js). No SDK here.

export const QUIET_MILLIS = 30_000;
const here = new Map<string, number>();

/** Whether this chat may sound now; if so, that it did is noted. */
export async function mayAlert(roomId: string, now = Date.now()): Promise<boolean> {
  if (now - (here.get(roomId) ?? -Infinity) < QUIET_MILLIS) return false;
  // Before anything is awaited: two messages at once are one sound.
  here.set(roomId, now);
  try {
    const cache = await caches.open("samtal.push");
    const name = new URL("__alerted", location.href).href;
    const all: Record<string, number> = (await (await cache.match(name))?.json()) ?? {};
    const last = all[roomId] ?? -Infinity;
    if (now - last < QUIET_MILLIS) {
      here.set(roomId, last);
      return false;
    }
    const recent = Object.fromEntries(Object.entries(all).filter(([, at]) => now - at < QUIET_MILLIS));
    await cache.put(name, new Response(JSON.stringify({ ...recent, [roomId]: now })));
  } catch {
    // No Cache Storage: what this page knows is enough.
  }
  return true;
}
