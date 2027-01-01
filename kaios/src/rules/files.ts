// Opens encrypted media: the specification's attachments, and BRG-9, the files Beeper's bridges encrypt their own way
// (MSC4571). The same checks as BeeperFiles.kt. WebCrypto only, so that Node can test it.

export interface EncryptedFile {
  url?: string;
  v?: string;
  key?: { k?: string };
  iv?: string;
  hashes?: { sha256?: string };
  floe_key?: string;
  floe_header?: string;
}

type Bytes = Uint8Array<ArrayBuffer>;

const FLOE = "com.beeper.floe.v1";
const SEGMENT = 4096;
const NONCE = 12;
/** The length in front of every segment, its nonce and its tag. */
const OVERHEAD = 4 + NONCE + 16;
/** AES-256-GCM, SHA-384, segments of 4 KiB and an IV of 32 bytes. */
const PARAMS = [0, 0, 0, 0, SEGMENT >> 8, SEGMENT & 255, 0, 0, 0, 32];
/** One key is good for this many segments. */
const ROTATION = 1 << 20;

const broken = (why: string) => new Error(`This file can't be opened: ${why}.`);

function base64(text: string | undefined): Bytes {
  if (!text) throw broken("part of its key is missing");
  return Uint8Array.from(atob(text.replace(/-/g, "+").replace(/_/g, "/")), (c) => c.charCodeAt(0));
}

const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((byte, i) => byte === b[i]);

async function checkHash(data: Bytes, hash: string): Promise<void> {
  if (!same(new Uint8Array(await crypto.subtle.digest("SHA-256", data)), base64(hash))) throw broken("it isn't what was sent");
}

const encode = (bytes: Uint8Array) => {
  let text = "";
  for (const byte of bytes) text += String.fromCharCode(byte);
  return btoa(text).replace(/=+$/, "");
};

/** An attachment as the specification encrypts it: AES-CTR with a key of its own, and the hash of what is uploaded. */
export async function encryptFile(plain: Bytes): Promise<{ data: Bytes; file: EncryptedFile }> {
  const key = await crypto.subtle.generateKey({ name: "AES-CTR", length: 256 }, true, ["encrypt", "decrypt"]);
  // The counter's half of the IV starts at zero.
  const iv = new Uint8Array(16);
  iv.set(crypto.getRandomValues(new Uint8Array(8)));
  const data = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-CTR", counter: iv, length: 64 }, key, plain));
  const { k } = await crypto.subtle.exportKey("jwk", key);
  return {
    data,
    file: {
      v: "v2",
      key: { kty: "oct", key_ops: ["encrypt", "decrypt"], alg: "A256CTR", k, ext: true } as EncryptedFile["key"],
      iv: encode(iv),
      hashes: { sha256: encode(new Uint8Array(await crypto.subtle.digest("SHA-256", data))) },
    },
  };
}

export async function decryptFile(data: Bytes, file: EncryptedFile): Promise<Bytes> {
  if (file.v === FLOE) return decryptFloe(data, file);
  if (file.v !== "v2") throw broken("it is encrypted in a way this app doesn't know");
  if (!file.hashes?.sha256) throw broken("it has no hash");
  await checkHash(data, file.hashes.sha256);
  const key = await crypto.subtle.importKey("raw", base64(file.key?.k), "AES-CTR", false, ["decrypt"]);
  return new Uint8Array(await crypto.subtle.decrypt({ name: "AES-CTR", counter: base64(file.iv), length: 64 }, key, data));
}

async function decryptFloe(data: Bytes, file: EncryptedFile): Promise<Bytes> {
  // The hash is not always there: the bridge may encrypt while the file is downloaded.
  if (file.hashes?.sha256) await checkHash(data, file.hashes.sha256);
  const key = base64(file.floe_key);
  const header = base64(file.floe_header);
  if (key.length !== 32 || header.length !== PARAMS.length + 64) throw broken("its key or header has the wrong length");
  if (!same(header.subarray(0, PARAMS.length), new Uint8Array(PARAMS))) throw broken("it uses other parameters");
  const iv = header.subarray(PARAMS.length, PARAMS.length + 32);

  // HKDF-Expand with SHA-384: one block, which is the most that is asked for.
  const derive = async (from: Bytes, purpose: string, suffix: Uint8Array, length: number): Promise<Bytes> => {
    const hmac = await crypto.subtle.importKey("raw", from, { name: "HMAC", hash: "SHA-384" }, false, ["sign"]);
    const info = new Uint8Array([...PARAMS, ...iv, ...new TextEncoder().encode(purpose), ...suffix, 1]);
    return new Uint8Array((await crypto.subtle.sign("HMAC", hmac, info)).slice(0, length));
  };
  const none = new Uint8Array();
  if (!same(await derive(key, "HEADER_TAG:", none, 32), header.subarray(PARAMS.length + 32))) {
    throw broken("its header doesn't belong to its key");
  }
  const messageKey = await derive(key, "MESSAGE_KEY:", none, 48);

  const segments = Math.max(1, Math.ceil(data.length / SEGMENT));
  if (data.length < (segments - 1) * SEGMENT + OVERHEAD) throw broken("it is cut short");
  const plain = new Uint8Array(data.length - segments * OVERHEAD);
  const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
  const number = (value: number) => {
    const bytes = new Uint8Array(8);
    new DataView(bytes.buffer).setBigUint64(0, BigInt(value));
    return bytes;
  };
  let segmentKey: CryptoKey | undefined;
  for (let at = 0; at < segments; at++) {
    const last = at === segments - 1;
    const start = at * SEGMENT;
    const end = last ? data.length : start + SEGMENT;
    if (view.getUint32(start) !== (last ? end - start : 0xffffffff)) throw broken("it is cut short");
    if (at % ROTATION === 0) {
      const raw = await derive(messageKey, "DEK:", number(at), 32);
      segmentKey = await crypto.subtle.importKey("raw", raw, "AES-GCM", false, ["decrypt"]);
    }
    const opened = await crypto.subtle.decrypt(
      { name: "AES-GCM", iv: data.subarray(start + 4, start + 4 + NONCE), additionalData: new Uint8Array([...number(at), last ? 1 : 0]) },
      segmentKey!,
      data.subarray(start + 4 + NONCE, end),
    ).catch(() => {
      throw broken("it isn't what was sent");
    });
    plain.set(new Uint8Array(opened), at * (SEGMENT - OVERHEAD));
  }
  return plain;
}
