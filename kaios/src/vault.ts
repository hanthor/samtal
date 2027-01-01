// What the first screen needs, kept encrypted in an IndexedDB of its own: the snapshot of recent chats and the
// outbox. The key is an AES-GCM key that WebCrypto won't give out, stored beside what it seals. That keeps names and
// messages out of the files as readable text, and no more: any script of this origin can use the key, and whoever
// can copy the whole profile has the key too. public/push-sw.js reads the same key for the chats' names.

export const VAULT = "samtal.instant";

export interface Sealed {
  iv: Uint8Array<ArrayBuffer>;
  data: ArrayBuffer;
}

let opening: Promise<IDBDatabase> | undefined;
let keying: Promise<CryptoKey> | undefined;
/** Signed out: nothing is written back by what was still under way. */
let wiped = false;

const done = <T>(request: IDBRequest<T>) =>
  new Promise<T>((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });

function database(): Promise<IDBDatabase> {
  if (wiped) return Promise.reject(new Error("Signed out"));
  return (opening ??= new Promise((resolve, reject) => {
    const request = indexedDB.open(VAULT, 1);
    request.onupgradeneeded = () => {
      request.result.createObjectStore("keys");
      request.result.createObjectStore("sealed");
    };
    request.onsuccess = () => {
      request.result.onversionchange = () => request.result.close();
      resolve(request.result);
    };
    request.onerror = () => ((opening = undefined), reject(request.error));
  }));
}

const store = async (name: "keys" | "sealed", mode: IDBTransactionMode = "readonly") =>
  (await database()).transaction(name, mode).objectStore(name);

function key(): Promise<CryptoKey> {
  return (keying ??= (async () => {
    const kept = await done<CryptoKey | undefined>((await store("keys")).get("key"));
    if (kept) return kept;
    const made = await crypto.subtle.generateKey({ name: "AES-GCM", length: 256 }, false, ["encrypt", "decrypt"]);
    // Whoever was first wins, so that nothing is sealed with a key that is then written over.
    await done((await store("keys", "readwrite")).add(made, "key")).catch(() => {});
    return (await done<CryptoKey>((await store("keys")).get("key")))!;
  })().catch((error) => {
    keying = undefined;
    throw error;
  }));
}

export async function seal(name: string, value: unknown): Promise<Sealed> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const additionalData = new TextEncoder().encode(name);
  const data = await crypto.subtle.encrypt({ name: "AES-GCM", iv, additionalData }, await key(), new TextEncoder().encode(JSON.stringify(value)));
  return { iv, data };
}

export async function put(name: string, value: unknown): Promise<void> {
  if (wiped) return;
  const sealed = await seal(name, value);
  if (wiped) return;
  const transaction = (await database()).transaction("sealed", "readwrite");
  transaction.objectStore("sealed").put(sealed, name);
  await new Promise<void>((resolve, reject) => {
    transaction.oncomplete = () => resolve();
    transaction.onerror = transaction.onabort = () => reject(transaction.error);
  });
}

/** Undefined where nothing is kept, or what is kept can't be opened. */
export async function get<T>(name: string): Promise<T | undefined> {
  try {
    const sealed = await done<Sealed | undefined>((await store("sealed")).get(name));
    if (!sealed) return;
    const additionalData = new TextEncoder().encode(name);
    const plain = await crypto.subtle.decrypt({ name: "AES-GCM", iv: sealed.iv, additionalData }, await key(), sealed.data);
    return JSON.parse(new TextDecoder().decode(plain)) as T;
  } catch {
    return;
  }
}

/** Takes away the key and everything sealed with it. */
export async function wipe(): Promise<void> {
  wiped = true;
  const open = await opening?.catch(() => undefined);
  open?.close();
  opening = keying = undefined;
  await new Promise<void>((resolve) => {
    const request = indexedDB.deleteDatabase(VAULT);
    request.onsuccess = request.onerror = request.onblocked = () => resolve();
  });
}

/** For signing in again without reloading. */
export function unwipe(): void {
  wiped = false;
}
