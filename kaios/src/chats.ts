// What the screens show of a room: the SDK's state, read through the rules in rules/.

import { EventType, type MatrixClient, type MatrixEvent, type Room } from "matrix-js-sdk";

import {
  type Bridge,
  BRIDGE_EVENT_TYPES,
  type Delivery,
  fromBridge,
  messageExtras,
  parseBridge,
  parseSendStatuses,
  saysDirect,
  SEND_STATUS_TYPE,
} from "./rules/bridges.ts";
import { clock } from "./media.ts";
import { conversationState, INBOX_DONE_EVENT_TYPE, LABELS_EVENT_TYPE } from "./rules/marks.ts";
import { isBeeper } from "./rules/servers.ts";

const beeperAccount = (client: MatrixClient) => isBeeper(client.getHomeserverUrl());

export function bridgeOf(room: Room): Bridge | null {
  for (const type of BRIDGE_EVENT_TYPES) {
    for (const event of room.currentState.getStateEvents(type)) {
      const bridge = parseBridge(event.getContent(), event.getSender() ?? null);
      if (bridge) return bridge;
    }
  }
  return null;
}

export const encrypted = (room: Room) => room.hasEncryptionStateEvent();

/** BRG-2: a chat with one person on a bridge goes by their name, and the bot is nobody in it. */
export function nameOf(client: MatrixClient, room: Room): string {
  const bridge = bridgeOf(room);
  if (!bridge?.botId) return room.name;
  const others = room
    .getMembers()
    .filter((m) => (m.membership === "join" || m.membership === "invite") && m.userId !== bridge.botId && m.userId !== client.getUserId());
  const named = !!room.currentState.getStateEvents(EventType.RoomName, "")?.getContent().name;
  const direct =
    others.length === 1 &&
    (bridge.roomType === "dm" || bridge.roomType === null || saysDirect(bridge, others[0].userId, beeperAccount(client)));
  if (direct) return others[0].name;
  return !named && others.length ? others.map((m) => m.name).join(", ") : room.name;
}

export function stateOf(client: MatrixClient, room: Room) {
  // The SDK types only the specification's account data.
  const account = client.getAccountData(LABELS_EVENT_TYPE as keyof import("matrix-js-sdk").AccountDataEvents);
  return conversationState({
    tags: Object.keys(room.tags),
    labelSettings: account?.getContent(),
    done: beeperAccount(client) ? room.getAccountData(INBOX_DONE_EVENT_TYPE)?.getContent() : undefined,
    lastTimestampMillis: room.getLastActiveTimestamp(),
  });
}

/** BRG-6: what the room's bridge bot reported about the account's own messages. */
export function deliveries(room: Room): Record<string, Delivery> {
  const botId = bridgeOf(room)?.botId;
  if (!botId) return {};
  const reports = room
    .getLiveTimeline()
    .getEvents()
    .filter((event) => event.getType() === SEND_STATUS_TYPE)
    .map((event) => ({ type: event.getType(), sender: event.getSender()!, origin_server_ts: event.getTs(), content: event.getContent() }));
  return parseSendStatuses(reports, botId);
}

/** What a message reads as, in the list and in the chat. */
export function textOf(event: MatrixEvent, bridged: boolean): string {
  if (event.isDecryptionFailure()) return "Can't read this message yet";
  if (event.isRedacted()) return "Message deleted";
  if (event.getType() === "m.room.encrypted") return "Decrypting…";
  const content = event.getContent();
  const extras = messageExtras(content, bridged);
  if (extras.videoCall !== null) return extras.videoCall ? "Video call" : "Voice call";
  if (extras.viewLimit) return "View-once media. Open it in the app it came from.";
  if (extras.unfetchedType) return "Media not fetched yet";
  const { msgtype, body } = content;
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
  return typeof body === "string" ? body : "";
}

export function isBridged(room: Room, event: MatrixEvent): boolean {
  return fromBridge(event.getSender()!, bridgeOf(room)?.botId ?? null);
}

/** BRG-7: a relayed message shows the writer's own name. */
export function writerOf(room: Room, event: MatrixEvent): { name: string; text: string } {
  const bridged = isBridged(room, event);
  const profile = messageExtras(event.getContent(), bridged).profile;
  const name = profile?.name ?? room.getMember(event.getSender()!)?.name ?? event.getSender()!;
  let text = textOf(event, bridged);
  if (profile?.inText && profile.name && text.startsWith(`${profile.name}: `)) text = text.slice(profile.name.length + 2);
  return { name, text };
}
