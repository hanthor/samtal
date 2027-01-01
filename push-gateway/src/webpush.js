// Web Push for one message: RFC 8291 (encryption, aes128gcm) and RFC 8292 (VAPID). Web Crypto only.

const encoder = new TextEncoder();
const CURVE = { name: "ECDH", namedCurve: "P-256" };
const SIGNING = { name: "ECDSA", namedCurve: "P-256" };
const RECORD_SIZE = 4096;

export function toBase64Url(bytes) {
  let text = "";
  for (const byte of new Uint8Array(bytes)) text += String.fromCharCode(byte);
  return btoa(text).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

export function fromBase64Url(text) {
  return Uint8Array.from(atob(text.replaceAll("-", "+").replaceAll("_", "/")), (char) => char.charCodeAt(0));
}

function concat(...parts) {
  const result = new Uint8Array(parts.reduce((length, part) => length + part.length, 0));
  let offset = 0;
  for (const part of parts) {
    result.set(part, offset);
    offset += part.length;
  }
  return result;
}

const hkdfKey = (secret) => crypto.subtle.importKey("raw", secret, "HKDF", false, ["deriveBits"]);
const hkdfWith = async (key, salt, info, length) =>
  new Uint8Array(await crypto.subtle.deriveBits({ name: "HKDF", hash: "SHA-256", salt, info }, key, length * 8));
async function hkdf(salt, secret, info, length) {
  return hkdfWith(await hkdfKey(secret), salt, info, length);
}

/**
 * The content key and nonce from one imported secret, derived together: importing the same secret for each was a
 * third HKDF import per push, and waiting for one before starting the other a round neither needed. The bytes are
 * the ones the two separate derivations made; the exact-vector tests pin them.
 */
async function contentKeyAndNonce(salt, secret, keyInfo, nonceInfo) {
  const key = await hkdfKey(secret);
  return Promise.all([hkdfWith(key, salt, keyInfo, 16), hkdfWith(key, salt, nonceInfo, 12)]);
}

/** The body for `Content-Encoding: aes128gcm`, readable only with the phone's private key. The last two are for tests. */
export async function encrypt(plaintext, p256dh, auth, sender = undefined, salt = crypto.getRandomValues(new Uint8Array(16))) {
  // Independent Web Crypto steps together, in the order their results are needed: nine sequential rounds become six.
  const [pair, phoneKey] = await Promise.all([
    sender ?? crypto.subtle.generateKey(CURVE, true, ["deriveBits"]),
    crypto.subtle.importKey("raw", p256dh, CURVE, false, []),
  ]);
  const [senderPublic, shared] = await Promise.all([
    crypto.subtle.exportKey("raw", pair.publicKey).then((key) => new Uint8Array(key)),
    crypto.subtle.deriveBits({ name: "ECDH", public: phoneKey }, pair.privateKey, 256).then((bits) => new Uint8Array(bits)),
  ]);
  const secret = await hkdf(auth, shared, concat(encoder.encode("WebPush: info\0"), p256dh, senderPublic), 32);
  const [contentKey, nonce] = await contentKeyAndNonce(
    salt, secret, encoder.encode("Content-Encoding: aes128gcm\0"), encoder.encode("Content-Encoding: nonce\0"),
  );
  const key = await crypto.subtle.importKey("raw", contentKey, "AES-GCM", false, ["encrypt"]);
  // 0x02 ends the last (here the only) record.
  const sealed = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce }, key, concat(plaintext, new Uint8Array([2]))));
  const header = new Uint8Array(21);
  header.set(salt);
  new DataView(header.buffer).setUint32(16, RECORD_SIZE);
  header[20] = senderPublic.length;
  return concat(header, senderPublic, sealed);
}

/** The public half of a private JWK, as browsers and Android take it: uncompressed, base64url. */
export function publicKey(jwk) {
  return toBase64Url(concat(new Uint8Array([4]), fromBase64Url(jwk.x), fromBase64Url(jwk.y)));
}

/**
 * The same for `Content-Encoding: aesgcm` (draft-ietf-webpush-encryption-04), which KaiOS's older push server is the
 * reason for: the salt and the sender's key travel in headers. The last two are for tests.
 */
export async function encryptAesgcm(plaintext, p256dh, auth, sender = undefined, salt = crypto.getRandomValues(new Uint8Array(16))) {
  const [pair, phoneKey] = await Promise.all([
    sender ?? crypto.subtle.generateKey(CURVE, true, ["deriveBits"]),
    crypto.subtle.importKey("raw", p256dh, CURVE, false, []),
  ]);
  const [senderPublic, shared] = await Promise.all([
    crypto.subtle.exportKey("raw", pair.publicKey).then((key) => new Uint8Array(key)),
    crypto.subtle.deriveBits({ name: "ECDH", public: phoneKey }, pair.privateKey, 256).then((bits) => new Uint8Array(bits)),
  ]);
  const secret = await hkdf(auth, shared, encoder.encode("Content-Encoding: auth\0"), 32);
  const length = (key) => new Uint8Array([0, key.length]);
  const context = concat(encoder.encode("P-256\0"), length(p256dh), p256dh, length(senderPublic), senderPublic);
  const [contentKey, nonce] = await contentKeyAndNonce(
    salt, secret,
    concat(encoder.encode("Content-Encoding: aesgcm\0"), context),
    concat(encoder.encode("Content-Encoding: nonce\0"), context),
  );
  const key = await crypto.subtle.importKey("raw", contentKey, "AES-GCM", false, ["encrypt"]);
  // Two bytes say how much padding follows: none.
  const body = new Uint8Array(await crypto.subtle.encrypt({ name: "AES-GCM", iv: nonce }, key, concat(new Uint8Array(2), plaintext)));
  return { body, salt, sender: senderPublic };
}

// The last header signed for each push server, and what it was signed for. A token is good for twelve hours, and signing one
// (importing the key, an ECDSA signature) was the gateway's whole cost on every push but the fetch itself;
// a worker that stays warm now signs about twice a day. The public half names the key, so a rotated key
// signs afresh. Kept an hour short of its expiry, so a push never carries a token about to lapse.
const signed = new Map(); // by push server, of which there are few

/** The Authorization header that lets this gateway, and nobody else, push to tokens registered with its key. */
export async function vapidHeader(jwk, audience, subject, now = Date.now()) {
  const forWhat = `${audience}\n${subject}\n${jwk.x}\n${jwk.y}`;
  const last = signed.get(audience);
  if (last?.forWhat === forWhat && now < last.until) return last.header ?? last.pending;
  const part = (value) => toBase64Url(encoder.encode(JSON.stringify(value)));
  const expires = Math.floor(now / 1000) + 12 * 3600;
  const unsigned = `${part({ typ: "JWT", alg: "ES256" })}.${part({ aud: audience, exp: expires, sub: subject })}`;
  // The signing is in the cache before it is awaited, so a cold worker handed twenty devices for one push server
  // signs once for all of them instead of twenty times. A failed signing is not cached: the next push tries again.
  const entry = { forWhat, until: (expires - 3600) * 1000, pending: null };
  signed.set(audience, entry);
  entry.pending = (async () => {
    try {
      const key = await crypto.subtle.importKey("jwk", { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y, d: jwk.d }, SIGNING, false, ["sign"]);
      const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, encoder.encode(unsigned));
      const header = `vapid t=${unsigned}.${toBase64Url(signature)}, k=${publicKey(jwk)}`;
      if (signed.get(audience) === entry) signed.set(audience, { forWhat, header, until: entry.until });
      return header;
    } catch (error) {
      if (signed.get(audience) === entry) signed.delete(audience);
      throw error;
    }
  })();
  return entry.pending;
}
