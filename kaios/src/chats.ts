// What the screens show of a room: the SDK's state, read through the rules in rules/.

import { EventType, type MatrixClient, type MatrixEvent, type Room } from "matrix-js-sdk";

import {
  type Bridge,
  BRIDGE_EVENT_TYPES,
  type Delivery,
  type Extras,
  fromBridge,
  messageExtras,
  parseBridge,
  parseSendStatuses,
  saysDirect,
  SEND_STATUS_TYPE,
} from "./rules/bridges.ts";
import { contactName } from "./contacts.ts";
import { clock } from "./media.ts";
import { withoutReplyFallback } from "./rules/features.ts";
import { isBeeper } from "./rules/servers.ts";

const beeperAccount = (client: MatrixClient) => isBeeper(client.getHomeserverUrl());

/**
 * A room's bridge, remembered against the state events it was parsed from: the list, a search
 * and the snapshot each ask every made chat, and parsing is object-walking done again for an
 * answer that only changes when those events are replaced, which is what is checked.
 */
const bridges = new WeakMap<Room, { events: MatrixEvent[]; bridge: Bridge | null }>();

export function bridgeOf(room: Room): Bridge | null {
  const events = BRIDGE_EVENT_TYPES.flatMap((type) => room.currentState.getStateEvents(type));
  const kept = bridges.get(room);
  if (kept && kept.events.length === events.length && kept.events.every((event, i) => event === events[i])) {
    return kept.bridge;
  }
  let bridge: Bridge | null = null;
  for (const event of events) {
    bridge = parseBridge(event.getContent(), event.getSender() ?? null);
    if (bridge) break;
  }
  bridges.set(room, { events, bridge });
  return bridge;
}

/** The account of the room's bridge bot. */
export const botOf = (room: Room) => bridgeOf(room)?.botId ?? null;

export const encrypted = (room: Room) => room.hasEncryptionStateEvent();

/** BRG-2: a chat with one person on a bridge goes by their name, and the bot is nobody in it. */
export function nameOf(client: MatrixClient, room: Room, bridge = bridgeOf(room)): string {
  if (!bridge?.botId) return room.name;
  const others = room
    .getMembers()
    .filter((m) => (m.membership === "join" || m.membership === "invite") && m.userId !== bridge.botId && m.userId !== client.getUserId());
  const named = !!room.currentState.getStateEvents(EventType.RoomName, "")?.getContent().name;
  const direct =
    others.length === 1 &&
    (bridge.roomType === "dm" || bridge.roomType === null || saysDirect(bridge, others[0].userId, beeperAccount(client)));
  if (direct) return contactName(others[0].userId) ?? others[0].name;
  return !named && others.length ? others.map((m) => contactName(m.userId) ?? m.name).join(", ") : room.name;
}

/** BRG-6: what the room's bridge bot reported about the account's own messages. */
export function deliveries(room: Room, botId = botOf(room)): Record<string, Delivery> {
  if (!botId) return {};
  const reports = room
    .getLiveTimeline()
    .getEvents()
    .filter((event) => event.getType() === SEND_STATUS_TYPE)
    .map((event) => ({ type: event.getType(), sender: event.getSender()!, origin_server_ts: event.getTs(), content: event.getContent() }));
  return parseSendStatuses(reports, botId);
}

/** What a message reads as, in the list and in the chat. `extras` is the caller's parse of the same content, if it has one. */
export function textOf(event: MatrixEvent, bridged: boolean, extras?: Extras): string {
  if (event.isDecryptionFailure()) return "Can't read this message yet";
  if (event.isRedacted()) return "Message deleted";
  if (event.getType() === "m.room.encrypted") return "Decrypting…";
  const content = event.getContent();
  extras ??= messageExtras(content, bridged);
  if (extras.videoCall !== null) return extras.videoCall ? "Video call" : "Voice call";
  if (extras.viewLimit) return "View-once media. Open it in the app it came from.";
  if (extras.unfetchedType) return "Media not fetched yet";
  const { msgtype, body } = content;
  if (event.getType().startsWith("m.call.") || event.getType().includes("rtc.notification")) return "Call";
  if (event.getType() === "m.sticker") return "🖼 Sticker";
  if (msgtype === "m.image") {
    // As the specification has it: the text is a caption only beside a file name that differs.
    let caption = content.filename && content.filename !== body ? String(body ?? "") : "";
    const relayed = extras.profile?.name ? `${extras.profile.name}: ` : undefined;
    if (relayed && caption.startsWith(relayed)) caption = caption.slice(relayed.length);
    return caption ? `📷 Photo: ${caption}` : "📷 Photo";
  }
  if (msgtype === "m.video") return "🎬 Video";
  if (msgtype === "m.audio") {
    const millis = Number(content.info?.duration ?? content["org.matrix.msc1767.audio"]?.duration ?? 0);
    const kind = content["org.matrix.msc3245.voice"] ? "Voice message" : "Audio";
    return millis > 0 ? `🎤 ${kind} ${clock(millis / 1000)}` : `🎤 ${kind}`;
  }
  if (msgtype === "m.file") return "📎 File";
  if (typeof body !== "string") return "";
  return event.replyEventId ? withoutReplyFallback(body) : body;
}

export function isBridged(event: MatrixEvent, botId: string | null): boolean {
  return fromBridge(event.getSender()!, botId);
}

/**
 * BRG-7: a relayed message shows the writer's own name. Whoever draws many passes the room's
 * bridge bot, parsed once, and a map to remember senders' names in for that one draw: a chat is
 * mostly a few people saying many things, and each name was looked up again per message.
 */
export function writerOf(
  room: Room,
  event: MatrixEvent,
  botId = botOf(room),
  names?: Map<string, string>,
): { name: string; text: string } {
  const bridged = isBridged(event, botId);
  const extras = messageExtras(event.getContent(), bridged);
  const profile = extras.profile;
  const sender = event.getSender()!;
  let name = profile?.name ?? names?.get(sender);
  if (name === undefined) {
    name = personName(room, sender);
    names?.set(sender, name);
  }
  let text = textOf(event, bridged, extras);
  if (profile?.inText && profile.name && text.startsWith(`${profile.name}: `)) text = text.slice(profile.name.length + 2);
  return { name, text };
}

/** A member by the name the phone's contacts have for them, else the room's. */
export function personName(room: Room, userId: string): string {
  return contactName(userId) ?? room.getMember(userId)?.name ?? userId;
}
