// The account: signing in, syncing and the encryption keys. Screens are in main.ts.

import {
  ClientEvent,
  createClient,
  IndexedDBStore,
  type LoginRequest,
  type MatrixClient,
  SyncState,
} from "matrix-js-sdk";
import { decodeRecoveryKey, deriveRecoveryKeyFromPassphrase } from "matrix-js-sdk/lib/crypto-api";

import { serverNameFromMxid } from "./rules/servers.ts";

export interface Session {
  baseUrl: string;
  userId: string;
  deviceId: string;
  accessToken: string;
}

const SESSION = "samtal.session";
const STORE = "samtal";
let secretKey: Uint8Array<ArrayBuffer> | undefined;

export function savedSession(): Session | undefined {
  const json = localStorage.getItem(SESSION);
  return json ? (JSON.parse(json) as Session) : undefined;
}

/** Turns a server name or address into the address of its client API. */
export async function resolveServer(input: string): Promise<string> {
  const text = input.trim().replace(/\/+$/, "");
  const name = serverNameFromMxid(text) ?? text;
  const url = /^https?:\/\//.test(name) ? name : `https://${name}`;
  try {
    const response = await fetch(`${url}/.well-known/matrix/client`);
    const base = response.ok ? (await response.json())["m.homeserver"]?.base_url : undefined;
    if (typeof base === "string") return base.replace(/\/+$/, "");
  } catch {
    // No discovery: the address itself is the server.
  }
  return url;
}

/** SRV-2: whether the server takes a password, the one way this app has beside Beeper's code. */
export async function takesPassword(baseUrl: string): Promise<boolean> {
  const { flows } = await createClient({ baseUrl }).loginFlows();
  return flows.some((flow) => flow.type === "m.login.password");
}

export async function login(baseUrl: string, request: LoginRequest): Promise<Session> {
  const response = await createClient({ baseUrl }).loginRequest({
    ...request,
    initial_device_display_name: "Samtal (KaiOS)",
  });
  const session = {
    baseUrl,
    userId: response.user_id,
    deviceId: response.device_id,
    accessToken: response.access_token,
  };
  localStorage.setItem(SESSION, JSON.stringify(session));
  return session;
}

export function clientFor(session: Session): MatrixClient {
  // Kept across launches, so that only the first sync downloads every chat.
  const store = new IndexedDBStore({ indexedDB, localStorage, dbName: STORE });
  return createClient({
    ...session,
    store,
    // Without a server of their own to ask, phones behind a router find each other through matrix.org's.
    fallbackICEServerAllowed: true,
    cryptoCallbacks: {
      getSecretStorageKey: async ({ keys }) => (secretKey ? [Object.keys(keys)[0], secretKey] : null),
    },
  });
}

/** Resolves once there are chats to show. `onTrouble` hears of a first sync that fails; it is tried again all the same. */
export async function start(client: MatrixClient, onTrouble: () => void): Promise<void> {
  await client.store.startup();
  await client.initRustCrypto({ cryptoDatabasePrefix: STORE });
  const ready = new Promise<void>((resolve) => {
    const onSync = (state: SyncState) => {
      if (state === SyncState.Error) onTrouble();
      if (state !== SyncState.Prepared && state !== SyncState.Syncing) return;
      client.off(ClientEvent.Sync, onSync);
      resolve();
    };
    client.on(ClientEvent.Sync, onSync);
  });
  // A small first page of each chat: a flip phone has little memory.
  await client.startClient({ initialSyncLimit: 10, lazyLoadMembers: true });
  await ready;
}

export async function isVerified(client: MatrixClient): Promise<boolean> {
  const status = await client.getCrypto()!.getDeviceVerificationStatus(client.getUserId()!, client.getDeviceId()!);
  return status?.crossSigningVerified ?? false;
}

/**
 * Verifies this device with the account's recovery key or passphrase, and turns on key backup so that
 * older messages can be read.
 */
export async function unlock(client: MatrixClient, input: string): Promise<void> {
  const defaultKey = await client.secretStorage.getKey();
  if (!defaultKey) throw new Error("This account has no recovery key yet. Set one up in another app first.");
  const [, info] = defaultKey;
  let key: Uint8Array<ArrayBuffer> | undefined;
  try {
    key = decodeRecoveryKey(input.trim());
  } catch {
    const phrase = info.passphrase;
    if (phrase) key = await deriveRecoveryKeyFromPassphrase(input, phrase.salt, phrase.iterations, phrase.bits);
  }
  if (!key || !(await client.secretStorage.checkKey(key, info))) throw new Error("That recovery key is not the right one.");
  secretKey = key;
  try {
    const crypto = client.getCrypto()!;
    await crypto.bootstrapCrossSigning({});
    await crypto.loadSessionBackupPrivateKeyFromSecretStorage();
    await crypto.checkKeyBackupAndEnable();
  } finally {
    secretKey = undefined;
  }
}

export async function logout(client: MatrixClient): Promise<void> {
  // A server that can't be reached must not keep the account on the phone.
  await client.logout(true).catch(() => client.stopClient());
  await client.clearStores({ cryptoDatabasePrefix: STORE }).catch(() => {});
  localStorage.clear();
}
