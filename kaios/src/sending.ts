// Sends the outbox with the SDK: only once the account is live, and never in the clear into an encrypted chat.

import { ClientEvent, EventStatus, type MatrixClient, type MatrixEvent, type Room, SyncState } from "matrix-js-sdk";

import { featuresOf, textContent } from "./actions.ts";
import { encrypted } from "./chats.ts";
import type { Outbox, Queued, Sender } from "./outbox.ts";
import { want } from "./window.ts";

const ownWith = (client: MatrixClient, room: Room, txnId: string): MatrixEvent | undefined =>
  room
    .getLiveTimeline()
    .getEvents()
    .find((event) => event.getSender() === client.getUserId() && (event.getTxnId() === txnId || event.getUnsigned().transaction_id === txnId));

function sender(client: MatrixClient): Sender {
  return {
    arrived: (one) => {
      const room = client.getRoom(one.roomId);
      const event = room && ownWith(client, room, one.txnId);
      return !!event && (!event.status || event.status === EventStatus.SENT);
    },
    check: async (one) => {
      // Not what was kept from last time: a chat can have turned encryption on since.
      if (client.getSyncState() !== SyncState.Syncing) return "wait";
      const room = client.getRoom(one.roomId);
      if (!room || room.getMyMembership() !== "join") return "You're no longer in this chat.";
      const most = featuresOf(room)?.maxTextLength;
      if (most && one.text.length > most) return `Too long for this network: ${most} characters at most.`;
      const secret = encrypted(room) || (await client.getCrypto()?.isEncryptionEnabledInRoom(room.roomId));
      if (secret) return client.getCrypto() && encrypted(room) ? "ok" : "wait";
      if (one.encrypted) return "This chat was encrypted and no longer says so. Not sent in the clear.";
      if (!one.early) return "ok";
      // Written before the account had loaded: the server is asked, so that nothing is taken on trust.
      try {
        await client.getStateEvent(room.roomId, "m.room.encryption", "");
        return "wait";
      } catch (error) {
        return (error as { errcode?: string }).errcode === "M_NOT_FOUND" ? "ok" : "wait";
      }
    },
    send: async (one: Queued) => {
      const room = client.getRoom(one.roomId)!;
      const target = one.replyTo && { getId: () => one.replyTo!.id, getSender: () => one.replyTo!.sender };
      try {
        await client.sendMessage(one.roomId, textContent(one.text, target as MatrixEvent | undefined) as any, one.txnId);
      } catch (error) {
        // The outbox keeps it; the SDK's own copy would be a second one, and hold its transaction ID.
        const echo = ownWith(client, room, one.txnId);
        if (echo?.status === EventStatus.NOT_SENT) client.cancelPendingEvent(echo);
        throw error;
      }
    },
    transient: (error) => {
      const { name, httpStatus } = error as { name?: string; httpStatus?: number };
      return name === "ConnectionError" || name === "AbortError" || httpStatus === 429 || (httpStatus ?? 0) >= 500;
    },
  };
}

/** Sends now and whenever the connection comes back; the answer asks for another try. */
export function sendQueued(client: MatrixClient, queue: Outbox): () => void {
  const how = sender(client);
  let later: ReturnType<typeof setTimeout> | undefined;
  let wait = 5000;
  const flush = async () => {
    clearTimeout(later);
    // A message may wait in a chat that hasn't been made.
    await want(queue.items().map((one) => one.roomId)).catch(() => {});
    await queue.flush(how).catch(() => {});
    // What is still waiting is tried again, less and less often.
    if (queue.items().some((one) => !one.failed)) {
      later = setTimeout(() => void flush(), wait);
      wait = Math.min(wait * 2, 60_000);
    } else wait = 5000;
  };
  const now = () => {
    wait = 5000;
    void flush();
  };
  client.on(ClientEvent.Sync, (state, before) => state === SyncState.Syncing && before !== SyncState.Syncing && now());
  addEventListener("online", now);
  now();
  return now;
}
