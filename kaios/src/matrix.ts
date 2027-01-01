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
import { SyncApi } from "matrix-js-sdk/lib/sync";

import { breathe } from "./breathe.ts";
import type { Raw } from "./peek.ts";
import { serverNameFromMxid } from "./rules/servers.ts";
import { SESSION, type Session } from "./session.ts";
import { wipe } from "./vault.ts";
import { isRestoring, windowStore } from "./window.ts";

export { savedSession, type Session } from "./session.ts";

// Loading works through thousands of rooms one after another without ever letting go: a key press waited for all of
// them. The SDK has no hook for it, so the step that every room goes through is wrapped.
const inject = SyncApi.prototype.injectRoomEvents;
SyncApi.prototype.injectRoomEvents = async function (this: SyncApi, ...args: any[]) {
  await breathe();
  return (inject as (...all: any[]) => Promise<void>).apply(this, args);
} as typeof inject;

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

const VERSIONS = "samtal.versions";
const FILTER = "samtal.filter";
const STORE = "samtal";
const FIRST_PAGE = 3;
let secretKey: Uint8Array<ArrayBuffer> | undefined;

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

/**
 * The requests that the SDK makes one after another before it syncs, answered from last time where the account has
 * been loaded before, and asked again once it has: call the answer then.
 */
function defer(client: MatrixClient, saved: boolean): () => void {
  const later: (() => unknown)[] = [];
  const api = client as any;

  // The filter's ID: the server keeps filters, and the SDK would ask for this one at every launch.
  const filtered = client.getOrCreateFilter.bind(client);
  client.getOrCreateFilter = async (name, filter) => {
    const definition = JSON.stringify(filter.getDefinition());
    const kept = JSON.parse(localStorage.getItem(FILTER) ?? "null");
    if (kept?.definition === definition) return kept.id as string;
    const id = await filtered(name, filter);
    localStorage.setItem(FILTER, JSON.stringify({ definition, id }));
    return id;
  };
  client.on(ClientEvent.Sync, (_state, _before, data) => {
    const code = (data?.error as { errcode?: string } | undefined)?.errcode;
    if (code === "M_UNKNOWN" || code === "M_NOT_FOUND") localStorage.removeItem(FILTER);
  });

  // What the server speaks changes when it is upgraded, not between two launches.
  const request = client.http.authedRequest.bind(client.http) as (...all: any[]) => Promise<any>;
  let answered = false;
  client.http.authedRequest = (async (...args: any[]) => {
    if (args[1] !== "/_matrix/client/versions") return request(...args);
    const kept = !answered && localStorage.getItem(VERSIONS);
    answered = true;
    if (kept) {
      later.push(async () => localStorage.setItem(VERSIONS, JSON.stringify(await request(...args))));
      return JSON.parse(kept);
    }
    const response = await request(...args);
    localStorage.setItem(VERSIONS, JSON.stringify(response));
    return response;
  }) as typeof client.http.authedRequest;

  if (saved) {
    // The push rules are in the saved account data, which sets them as it loads; the SDK would wait for the
    // server's before that, and then write its own answer over them.
    let rules = client.pushRules;
    Object.defineProperty(client, "pushRules", { get: () => rules, set: (value) => value && (rules = value), configurable: true });
    const ask = client.getPushRules.bind(client);
    client.getPushRules = () => {
      client.getPushRules = ask;
      later.push(ask);
      return Promise.resolve(rules!);
    };
    // Nothing is shown that needs what the server can do, or where its calls go through.
    for (const name of ["serverCapabilitiesService", "cachedRtcTransports"]) {
      const service = api[name];
      const start = service.start.bind(service);
      service.start = () => later.push(start);
    }
  }
  return () => setTimeout(() => later.splice(0).forEach((run) => void Promise.resolve(run()).catch(() => {})), 3000);
}

export interface Early {
  /** The client, before it asks the server for anything. */
  made?: (client: MatrixClient) => void;
  /** With nothing saved to show, the first sync failed. It is tried again all the same. */
  trouble?: () => void;
  /** The encryption is ready, the account not yet: messages can be opened. */
  decrypt?: (open: (raw: Raw) => Promise<{ type: string; content: Record<string, any> } | undefined>) => void;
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

export async function start(session: Session, early: Early = {}): Promise<MatrixClient> {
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
  early.made?.(client);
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
  windowStore(client, store);
  const events = [RoomStateEvent.Events, RoomMemberEvent.Membership] as const;
  const earlier = events.map((name) => new Set<unknown>(client.listeners(name)));
  const caughtUp = defer(client, saved);
  await client.initRustCrypto({ cryptoDatabasePrefix: STORE });
  // Rooms that are made later (window.ts) are as little news to the encryption as those made while loading.
  if (saved) {
    events.forEach((name, i) => {
      for (const listener of client.listeners(name).filter((l) => !earlier[i].has(l))) {
        client.off(name, listener as any);
        client.on(name, ((...args: any[]) => isRestoring(args[0]?.getRoomId?.()) || (listener as any)(...args)) as any);
      }
    });
  }
  // Before loading turns decryption off: what the first screen is waiting to read.
  const decrypt = client.decryptEventIfNeeded.bind(client);
  early.decrypt?.(async (raw) => {
    const event = client.getEventMapper({ decrypt: false })(raw);
    await decrypt(event);
    return event.isDecryptionFailure() ? undefined : { type: event.getType(), content: event.getContent() };
  });
  const resume = whileLoading(
    client,
    // What the encryption listens with: the listeners that it has just added.
    saved ? events.flatMap((name, i) => client.listeners(name).filter((l) => !earlier[i].has(l)).map((l) => [name, l] as const)) : [],
  );
  const ready = new Promise<void>((resolve) => {
    const onSync = (state: SyncState) => {
      resume();
      if (state === SyncState.Error && !saved) early.trouble?.();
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
  // Sliding sync is no way out: Beeper's leaves out every bridged chat (SYN-1). What shortens later launches is
  // window.ts, which makes only the recent chats out of what was saved.
  await client.startClient({ initialSyncLimit: FIRST_PAGE, lazyLoadMembers: true, filter });
  await ready;
  caughtUp();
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
  await wipe();
  localStorage.clear();
}
