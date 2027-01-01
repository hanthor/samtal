// The account: signing in, syncing and the encryption keys. Screens are in main.ts.

import {
  ClientEvent,
  createClient,
  Filter,
  IndexedDBStore,
  type LoginRequest,
  type MatrixClient,
  RoomMemberEvent,
  RoomStateEvent,
  SyncState,
} from "matrix-js-sdk";
import { decodeRecoveryKey, deriveRecoveryKeyFromPassphrase } from "matrix-js-sdk/lib/crypto-api";
import { type Logger, logger as sdkLogger } from "matrix-js-sdk/lib/logger";

import { serverNameFromMxid } from "./rules/servers.ts";

export interface Session {
  baseUrl: string;
  userId: string;
  deviceId: string;
  accessToken: string;
}

/** The SDK narrates every step through the console, which costs the phone seconds at each launch. */
const quiet: Logger = {
  trace: () => {},
  debug: () => {},
  info: () => {},
  warn: (...said) => console.warn(...said),
  error: (...said) => console.error(...said),
  getChild: () => quiet,
};
(sdkLogger as unknown as { setLevel(level: "warn"): void }).setLevel("warn");

const SESSION = "samtal.session";
const STORE = "samtal";
const FIRST_PAGE = 3;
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

/**
 * Leaves out, until the account has loaded, the work that loading would repeat at every launch; call the answer
 * when it has.
 *
 * Nothing is decrypted: that would be every kept message of every chat, and the screens ask for what they draw.
 * And where what loads is what was saved, the encryption isn't told of its members again. It saw them when they
 * arrived; told again, it drops the key of every room somebody has ever left and looks up everyone in every other.
 */
function whileLoading(client: MatrixClient, listeners: (readonly [any, any])[]): () => void {
  const decrypt = client.decryptEventIfNeeded;
  client.decryptEventIfNeeded = () => Promise.resolve();
  for (const [name, listener] of listeners) client.off(name, listener);
  let done = false;
  return () => {
    if (done) return;
    done = true;
    client.decryptEventIfNeeded = decrypt;
    for (const [name, listener] of listeners) client.on(name, listener);
  };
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

export async function start(session: Session): Promise<MatrixClient> {
  // Kept across launches, so that only the first sync downloads every chat.
  const store = new IndexedDBStore({ indexedDB, localStorage, dbName: STORE });
  const client = createClient({
    ...session,
    store,
    logger: quiet,
    // No calls yet: without this every launch asks for a TURN server and watches every room for calls.
    disableVoip: true,
    cryptoCallbacks: {
      getSecretStorageKey: async ({ keys }) => (secretKey ? [Object.keys(keys)[0], secretKey] : null),
    },
  });
  // The other half of the above: a call session for every room, thousands of them.
  client.matrixRTC.start = () => {};
  // From room version 11 on, what a redaction takes away is named in its content; the SDK looks beside it, where
  // a server only "should" repeat it. Spindle doesn't, and deleted messages and reactions would stay. Every event
  // from the server goes through the mapper, one's own redaction coming back too.
  const mapper = client.getEventMapper.bind(client);
  client.getEventMapper = (options) => {
    const map = mapper(options);
    return (raw) => {
      const redacts = raw.type === "m.room.redaction" && !(raw as { redacts?: string }).redacts && raw.content?.redacts;
      if (typeof redacts === "string") (raw as { redacts?: string }).redacts = redacts;
      return map(raw);
    };
  };
  await store.startup();
  const saved = !!(await store.getSavedSyncToken());
  const events = [RoomStateEvent.Events, RoomMemberEvent.Membership] as const;
  const earlier = events.map((name) => new Set<unknown>(client.listeners(name)));
  await client.initRustCrypto({ cryptoDatabasePrefix: STORE });
  const resume = whileLoading(
    client,
    // What the encryption listens with: the listeners that it has just added.
    saved ? events.flatMap((name, i) => client.listeners(name).filter((l) => !earlier[i].has(l)).map((l) => [name, l] as const)) : [],
  );
  const ready = new Promise<void>((resolve) => {
    const onSync = (state: SyncState) => {
      resume();
      if (state !== SyncState.Prepared && state !== SyncState.Syncing) return;
      client.off(ClientEvent.Sync, onSync);
      resolve();
    };
    client.on(ClientEvent.Sync, onSync);
  });
  // With thousands of chats, what isn't shown isn't asked for: who is online and who is typing.
  const filter = new Filter(session.userId);
  filter.setDefinition({ presence: { not_types: ["*"] }, room: { ephemeral: { types: ["m.receipt"] } } });
  // On the first sync each chat brings only what its row in the list needs; a chat loads the rest when opened.
  // Sliding sync is no way out: Beeper's leaves out every bridged chat (SYN-1).
  await client.startClient({ initialSyncLimit: FIRST_PAGE, lazyLoadMembers: true, filter });
  await ready;
  return client;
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
