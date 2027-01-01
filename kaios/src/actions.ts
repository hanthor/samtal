// MSG-1 and MSG-4: what is done to a message. The screens are in message-ui.ts, the rules in rules/features.ts.

import { EventStatus, type MatrixClient, type MatrixEvent, type Room } from "matrix-js-sdk";

import { botOf, encrypted, isBridged } from "./chats.ts";
import { messageExtras } from "./rules/bridges.ts";
import {
  type Actions,
  messageActions,
  parseRoomFeatures,
  ROOM_FEATURES_TYPE,
  type RoomFeatures,
  withoutReplyFallback,
} from "./rules/features.ts";

type Content = Record<string, any>;

const ATTACHMENTS = ["m.image", "m.video", "m.audio", "m.file", "m.location"];

/** What the room's bridge says its network can do; null where nothing is said. */
export function featuresOf(room: Room): RoomFeatures | null {
  const events = room.currentState.getStateEvents(ROOM_FEATURES_TYPE);
  const first = [...events].sort((a, b) => (a.getStateKey()! < b.getStateKey()! ? -1 : 1))[0];
  return parseRoomFeatures(first?.getContent());
}

const attached = (event: MatrixEvent) => event.getType() === "m.sticker" || ATTACHMENTS.includes(event.getContent().msgtype!);

/** The words of a message: its text, or the caption of what it carries. */
export function plainText(room: Room, event: MatrixEvent): string {
  if (event.isRedacted() || event.isDecryptionFailure() || event.getType() === "m.room.encrypted") return "";
  const content = event.getContent();
  let body = typeof content.body === "string" ? content.body : "";
  if (attached(event)) body = content.filename && content.filename !== body ? body : "";
  else if (event.replyEventId) body = withoutReplyFallback(body);
  const profile = messageExtras(content, isBridged(event, botOf(room))).profile;
  if (profile?.inText && profile.name && body.startsWith(`${profile.name}: `)) body = body.slice(profile.name.length + 2);
  return body;
}

/** The server has it: its own echo may still be on the way, and from some servers doesn't say which send it was. */
export const onServer = (event: MatrixEvent) =>
  (!event.status || event.status === EventStatus.SENT) && !!event.getId()?.startsWith("$");

export function actionsOf(client: MatrixClient, room: Room, event: MatrixEvent, now = Date.now()): Actions {
  const content = event.getContent();
  const extras = messageExtras(content, isBridged(event, botOf(room)));
  const type = event.getType();
  return messageActions(
    {
      own: event.getSender() === client.getUserId(),
      deleted: event.isRedacted(),
      unreadable: event.isDecryptionFailure() || type === "m.room.encrypted",
      call: extras.videoCall !== null || type.startsWith("m.call.") || type.includes("rtc.notification"),
      onServer: onServer(event),
      text: plainText(room, event),
      attachment: attached(event),
      viewOnce: !!extras.viewLimit || !!extras.unfetchedType,
      editable: type === "m.room.message" && ["m.text", "m.emote", "m.notice"].includes(content.msgtype!),
      edited: !!event.replacingEvent(),
      ageMillis: now - event.getTs(),
    },
    featuresOf(room),
  );
}

// Reactions

export interface Reaction {
  key: string;
  /** Who reacted with it, each once. */
  senders: string[];
  /** This account's own event, to take it back with. */
  mine?: MatrixEvent;
}

export function reactionsOf(client: MatrixClient, room: Room, eventId: string): Reaction[] {
  const events = room.relations.getChildEventsForEvent(eventId, "m.annotation", "m.reaction")?.getRelations() ?? [];
  const all = new Map<string, Reaction>();
  for (const event of [...events].sort((a, b) => a.getTs() - b.getTs())) {
    const key = event.getRelation()?.key;
    if (event.isRedacted() || event.status === EventStatus.CANCELLED || !key) continue;
    const reaction = all.get(key) ?? { key, senders: [] };
    const sender = event.getSender()!;
    if (!reaction.senders.includes(sender)) reaction.senders.push(sender);
    if (sender === client.getUserId()) reaction.mine = event;
    all.set(key, reaction);
  }
  return [...all.values()];
}

/** Adds the account's reaction, or takes it back. */
export async function toggleReaction(client: MatrixClient, room: Room, eventId: string, key: string): Promise<void> {
  const mine = reactionsOf(client, room, eventId).find((one) => one.key === key)?.mine;
  if (!mine) {
    await client.sendEvent(room.roomId, "m.reaction" as any, {
      "m.relates_to": { rel_type: "m.annotation", event_id: eventId, key },
    } as any);
  } else if (onServer(mine)) await client.redactEvent(room.roomId, mine.getId()!);
  else if (mine.status === EventStatus.NOT_SENT || mine.status === EventStatus.QUEUED) client.cancelPendingEvent(mine);
}

// What is sent. A contact's name is never part of it.

export function textContent(text: string, replyTo?: MatrixEvent): Content {
  const content: Content = { msgtype: "m.text", body: text };
  if (replyTo) {
    content["m.relates_to"] = { "m.in_reply_to": { event_id: replyTo.getId() } };
    content["m.mentions"] = { user_ids: [replyTo.getSender()] };
  }
  return content;
}

export function editContent(text: string, original: MatrixEvent): Content {
  const msgtype = original.getContent().msgtype;
  return {
    msgtype,
    body: `* ${text}`,
    "m.mentions": {},
    "m.new_content": { msgtype, body: text, "m.mentions": {} },
    "m.relates_to": { rel_type: "m.replace", event_id: original.getId() },
  };
}

const FORWARDED = [
  "msgtype", "url", "file", "info", "filename", "geo_uri",
  "org.matrix.msc3245.voice", "org.matrix.msc1767.audio", "org.matrix.msc1767.file",
];

/** The message again, without what ties it to its chat: replies, relations, mentions and relayed profiles. */
export function forwardContent(room: Room, event: MatrixEvent): { type: string; content: Content } {
  const from = event.getContent() as Content;
  const content: Content = Object.fromEntries(FORWARDED.filter((key) => key in from).map((key) => [key, from[key]]));
  const text = plainText(room, event);
  // The formatted form may quote the message that was replied to, or name a relayed writer.
  if (text === from.body && from.format && !event.replyEventId) {
    content.format = from.format;
    content.formatted_body = from.formatted_body;
  }
  content.body = attached(event) && !text ? from.body : text;
  return { type: event.getType() === "m.sticker" ? "m.sticker" : "m.room.message", content };
}

/** Why the chat can't be given this message, or null when it can. */
export function cannotForward(source: Room, event: MatrixEvent, target: Room): string | null {
  const { type, content } = forwardContent(source, event);
  // The key of an encrypted file would go out in the clear.
  if (content.file && !encrypted(target)) return "An encrypted file can't go to a chat that isn't encrypted.";
  const features = featuresOf(target);
  if (!features) return null;
  if (!attached(event) || content.msgtype === "m.location") {
    return features.maxTextLength !== null && String(content.body).length > features.maxTextLength ? "Too long for that chat." : null;
  }
  const mimeType = String(content.info?.mimetype ?? "application/octet-stream");
  const size = Number(content.info?.size ?? 0);
  const kind =
    type === "m.sticker" ? "m.sticker"
    : content["org.matrix.msc3245.voice"] ? "org.matrix.msc3245.voice"
    : content.msgtype === "m.audio" ? "m.audio"
    : features.attachmentKind(mimeType);
  let answer = features.checkFile(kind, mimeType, size);
  // Audio goes out as a plain file where the network has no audio of its own.
  if (answer === "unsupported" && kind === "m.audio") answer = features.checkFile("m.file", mimeType, size);
  return answer === "ok" ? null : answer === "tooLarge" ? "Too large for that chat." : "That chat's network can't take this.";
}
