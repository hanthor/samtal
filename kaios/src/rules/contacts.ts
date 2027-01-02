// BPR-6 and BRG-10: names from a phone's contacts for people on iMessage. The same rules as BridgedContacts.kt and
// ContactNames.kt.

export const CONTACT_NAMES_TYPE = "dev.send.contact_names";
const INFO = "dev.send.contact_names.v1";

const IMESSAGE_USER = /^@[a-z0-9-]*imessage[a-z0-9-]*_(.+):beeper\.local$/;

/** The bridged person's phone number or email address, where their Matrix ID is made of it: iMessage on Beeper. */
export function contactAddress(userId: string): string | null {
  if (!userId.endsWith(":beeper.local") || !userId.includes("imessage")) return null;
  const written = IMESSAGE_USER.exec(userId)?.[1];
  if (!written) return null;
  const decoded = written.replace(/=([0-9a-fA-F]{2})|_([a-z_])/g, (_, hex: string, letter: string) =>
    hex ? String.fromCharCode(parseInt(hex, 16)) : letter.toUpperCase(),
  );
  const address = decoded.replace(/^tel:/, "").replace(/^mailto:/, "");
  const digits = address.replace(/^\+/, "");
  // Shorter ones are the numbers of services, which belong to one country's network.
  if (digits.length >= 8 && digits.length <= 15 && digits[0] !== "0" && /^[0-9]+$/.test(digits)) return `+${digits}`;
  return address.indexOf("@") > 0 ? address.toLowerCase() : null;
}

/** BPR-3: an international number as typed, else null. */
export function phoneNumber(typed: string): string | null {
  const spaced = typed.replace(/[\s.\-]/g, "").replace(/^(\(?\+[1-9][0-9]{0,2}\)?)\(0\)/, "$1");
  if (spaced.includes("(0")) return null;
  const number = spaced.replace(/[()]/g, "");
  return /^\+[1-9][0-9]{6,14}$/.test(number) ? number : null;
}

const unbase64 = (text: string) => Uint8Array.from(atob(text), (c) => c.charCodeAt(0));

/** The key both apps make from the key backup's private key, which only the account's verified devices hold. */
export async function contactNamesKey(backupKey: Uint8Array<ArrayBuffer>): Promise<Uint8Array<ArrayBuffer>> {
  const base = await crypto.subtle.importKey("raw", backupKey, "HKDF", false, ["deriveBits"]);
  const parameters = { name: "HKDF", hash: "SHA-256", salt: new Uint8Array(32), info: new TextEncoder().encode(INFO) };
  return new Uint8Array(await crypto.subtle.deriveBits(parameters, base, 256));
}

/** The names in the account data event, by address; null when there are none to be had with this key. */
export async function openContactNames(
  backupKey: Uint8Array<ArrayBuffer>,
  userId: string,
  content: unknown,
): Promise<Record<string, string> | null> {
  const { v, iv, ciphertext } = (content ?? {}) as Record<string, unknown>;
  if (v !== 1 || typeof iv !== "string" || typeof ciphertext !== "string") return null;
  try {
    const key = await crypto.subtle.importKey("raw", await contactNamesKey(backupKey), "AES-GCM", false, ["decrypt"]);
    const plain = await crypto.subtle.decrypt(
      { name: "AES-GCM", iv: unbase64(iv), additionalData: new TextEncoder().encode(`${CONTACT_NAMES_TYPE}|1|${userId}`) },
      key,
      unbase64(ciphertext),
    );
    const names: unknown = JSON.parse(new TextDecoder().decode(plain)).names;
    if (typeof names !== "object" || !names) return null;
    return Object.fromEntries(Object.entries(names).filter((entry): entry is [string, string] => typeof entry[1] === "string" && entry[1] !== ""));
  } catch {
    // Another key, or not what was written.
    return null;
  }
}
