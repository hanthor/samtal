// The names people on iMessage go by: the phone's own contacts first, where KaiOS lets the app read them, then what
// the Android app published, encrypted, in the account data (rules/contacts.ts). Both are kept in memory only.

import { type AccountDataEvents, ClientEvent, type MatrixClient } from "matrix-js-sdk";
import { CryptoEvent } from "matrix-js-sdk/lib/crypto-api";

import { contactAddress, CONTACT_NAMES_TYPE, openContactNames, phoneNumber } from "./rules/contacts.ts";

let published = new Map<string, string>();
const own = new Map<string, string>();
let asked = false;
let said: () => void = () => {};
/** Bumped when the names change, so a name remembered elsewhere can tell it is stale. */
let version = 0;
export const contactVersion = (): number => version;

/** The contact's name of a person, if they are known by one. Nothing is read before someone it could name is shown. */
export function contactName(userId: string): string | undefined {
  const address = contactAddress(userId);
  if (!address) return;
  if (!asked) {
    asked = true;
    // Not in the middle of drawing; and a phone without the service is left alone.
    setTimeout(() => void readPhoneContacts().then((found) => found && (version++, said()), () => {}));
  }
  return own.get(address) ?? published.get(address);
}

/** Reads the published names now, and again when they change or this device gets the key to them. */
export function watchContacts(client: MatrixClient, changed: () => void): void {
  said = changed;
  let latest = 0;
  const load = async () => {
    const turn = ++latest;
    // The SDK types only the specification's account data.
    const content = client.getAccountData(CONTACT_NAMES_TYPE as keyof AccountDataEvents)?.getContent() as
      | Record<string, unknown>
      | undefined;
    let names: Record<string, string> | null = null;
    if (content?.ciphertext) {
      const key = await client.getCrypto()!.getSessionBackupPrivateKey();
      if (key) names = await openContactNames(new Uint8Array(key), client.getUserId()!, content);
    }
    if (turn !== latest || (!names && !published.size)) return;
    published = new Map(Object.entries(names ?? {}));
    version++;
    changed();
  };
  const reload = () => void load().catch(() => {});
  client.on(ClientEvent.AccountData, (event) => {
    if (event.getType() === CONTACT_NAMES_TYPE) reload();
  });
  client.on(CryptoEvent.KeyBackupDecryptionKeyCached, reload);
  reload();
}

// KaiOS 3 and later: the contacts service of the phone's api-daemon, for a privileged app with the "contacts"
// permission. From the service's definition and KaiOS's documentation; not tried on a KaiOS 4 phone.

const DAEMON = "http://127.0.0.1/api/v1/";
const BATCH = 50;

interface Field {
  value?: string;
}

interface Contact {
  name?: string;
  tel?: Field[];
  email?: Field[];
}

const load = (path: string) =>
  new Promise<void>((resolve, reject) => {
    const script = document.createElement("script");
    script.src = DAEMON + path;
    script.onload = () => resolve();
    script.onerror = () => reject(new Error(`No ${path}`));
    document.head.append(script);
  });

/** Whether any were found. */
async function readPhoneContacts(): Promise<boolean> {
  const external = (navigator as any).b2g?.externalapi;
  if (!external) return false;
  const globals = window as any;
  for (const path of ["shared/core.js", "shared/session.js", "contacts/service.js"]) await load(path);
  const token = await external.getToken();
  const session = new globals.lib_session.Session();
  await new Promise<void>((resolve, reject) => {
    const late = setTimeout(() => reject(new Error("The phone did not answer")), 5000);
    const failed = () => reject(new Error("No session"));
    session.open("websocket", "127.0.0.1", token, {
      onsessionconnected: () => (clearTimeout(late), resolve()),
      onsessionconnectionerror: failed,
      onsessiondisconnected: failed,
    });
  });
  const service = await globals.lib_contacts.ContactsManager.get(session);
  if (!(await service.getCount())) return false;
  const cursor = await service.getAll(
    { sortBy: globals.lib_contacts.SortOption.NAME, sortOrder: globals.lib_contacts.Order.ASCENDING },
    BATCH,
    false,
  );
  try {
    for (;;) {
      // The cursor ends by refusing.
      const batch: Contact[] = await cursor.next().catch(() => []);
      if (!batch.length) break;
      for (const { name, tel, email } of batch) {
        if (!name?.trim()) continue;
        // A number saved without its country code could be anybody's, and is left out.
        const addresses = [
          ...(tel ?? []).map((field) => phoneNumber(field.value ?? "")),
          ...(email ?? []).map((field) => field.value?.trim().toLowerCase()),
        ];
        for (const address of addresses) if (address && !own.has(address)) own.set(address, name.trim());
      }
    }
  } finally {
    cursor.release?.();
  }
  return own.size > 0;
}
