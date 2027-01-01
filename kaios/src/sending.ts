// Sends the outbox with the SDK: only once the account is live, and never in the clear into an encrypted chat.

import { ClientEvent, EventStatus, type MatrixClient, type MatrixEvent, type Room, SyncState } from "matrix-js-sdk";

import { featuresOf, textContent } from "./actions.ts";
import { encrypted } from "./chats.ts";
import type { Outbox, Queued, Sender } from "./outbox.ts";
import { featureKind, mediaContent } from "./outgoing.ts";
import { encryptFile } from "./rules/files.ts";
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
      const left = "You're no longer in this chat.";
      // A chat joined since the store was last written isn't here yet right after a launch: the server knows.
      if (!room) return (await client.getJoinedRooms()).joined_rooms.includes(one.roomId) ? "wait" : left;
      if (room.getMyMembership() !== "join") return left;
      const features = featuresOf(room);
      if (one.media) {
        const answer = features?.checkFile(featureKind(one.media.kind), one.media.mimetype, one.media.size) ?? "ok";
        if (answer !== "ok") return answer === "tooLarge" ? "Too large for this network." : "This chat's network can't take this.";
      } else if (features?.maxTextLength && one.text.length > features.maxTextLength) {
        return `Too long for this network: ${features.maxTextLength} characters at most.`;
      }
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
    upload: async (one, bytes, abortController, progress) => {
      const room = client.getRoom(one.roomId)!;
      // Whatever says the chat is encrypted is enough: encrypting when in doubt costs nothing.
      const secret = one.encrypted || encrypted(room) || (await client.getCrypto()?.isEncryptionEnabledInRoom(room.roomId));
      const sealed = secret ? await encryptFile(bytes) : undefined;
      const type = sealed ? "application/octet-stream" : one.media!.mimetype;
      const uploading = client.uploadContent(new Blob([sealed?.data ?? bytes], { type }), {
        abortController,
        type,
        includeFilename: false,
        progressHandler: ({ loaded, total }) => progress(total ? loaded / total : 0),
      });
      const { content_uri: url } = await uploading.catch((error: Error) => {
        // The SDK gives up on a line that has said nothing for 30 s, which is no reason to give up on the file.
        if (error.message === "Timeout") error.name = "ConnectionError";
        throw error;
      });
      return sealed ? { file: { ...sealed.file, url } } : { url };
    },
    stale: (one) => {
      const room = client.getRoom(one.roomId);
      return !!room && encrypted(room) && !one.uploaded?.file;
    },
    send: async (one: Queued) => {
      const room = client.getRoom(one.roomId)!;
      const target = one.replyTo && { getId: () => one.replyTo!.id, getSender: () => one.replyTo!.sender };
      try {
        const content = one.media ? mediaContent(one) : textContent(one.text, target as MatrixEvent | undefined);
        await client.sendMessage(one.roomId, content as any, one.txnId);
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
