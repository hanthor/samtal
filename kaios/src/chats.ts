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
import { conversationState, INBOX_DONE_EVENT_TYPE, LABELS_EVENT_TYPE, type Marks } from "./rules/marks.ts";
import { isBeeper } from "./rules/servers.ts";

export const beeperAccount = (client: MatrixClient) => isBeeper(client.getHomeserverUrl());

/**
 * What every room in a redraw shares, worked out once for the redraw: whether this is a Beeper account (a URL parse)
 * and the label settings (an account-data read). Per room, an account with thousands of chats paid both thousands of
 * times for the same answer.
 */
export function accountOf(client: MatrixClient) {
  // The SDK types only the specification's account data.
  const account = client.getAccountData(LABELS_EVENT_TYPE as keyof import("matrix-js-sdk").AccountDataEvents);
  return { beeper: beeperAccount(client), labelSettings: account?.getContent() as Marks["labelSettings"] };
}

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
export function nameOf(client: MatrixClient, room: Room, bridge: Bridge | null, beeper: boolean): string {
  if (!bridge?.botId) return room.name;
  const others = room
    .getMembers()
    .filter((m) => (m.membership === "join" || m.membership === "invite") && m.userId !== bridge.botId && m.userId !== client.getUserId());
  const named = !!room.currentState.getStateEvents(EventType.RoomName, "")?.getContent().name;
  const direct =
    others.length === 1 &&
    (bridge.roomType === "dm" || bridge.roomType === null || saysDirect(bridge, others[0].userId, beeper));
  if (direct) return others[0].name;
  return !named && others.length ? others.map((m) => m.name).join(", ") : room.name;
}

export function stateOf(room: Room, account: ReturnType<typeof accountOf>, lastTimestampMillis: number) {
  return conversationState({
    tags: Object.keys(room.tags),
    labelSettings: account.labelSettings,
    done: account.beeper ? room.getAccountData(INBOX_DONE_EVENT_TYPE)?.getContent() : undefined,
    lastTimestampMillis,
  });
}

/** BRG-6: what the room's bridge bot reported about the account's own messages. */
export function deliveries(room: Room, botId: string | null): Record<string, Delivery> {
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
  if (event.getType() === "m.call.invite") return "📞 Voice call";
  extras ??= messageExtras(content, bridged);
  if (extras.videoCall !== null) return extras.videoCall ? "Video call" : "Voice call";
  if (extras.viewLimit) return "View-once media. Open it in the app it came from.";
  if (extras.unfetchedType) return "Media not fetched yet";
  const { msgtype, body } = content;
  if (msgtype === "m.image") return "📷 Photo";
  if (msgtype === "m.video") return "🎬 Video";
  if (msgtype === "m.audio") return "🎤 Audio";
  if (msgtype === "m.file") return "📎 File";
  return typeof body === "string" ? body : "";
}

export function isBridged(event: MatrixEvent, botId: string | null): boolean {
  return fromBridge(event.getSender()!, botId);
}

/** BRG-7: a relayed message shows the writer's own name. The room's bridge bot is the caller's, parsed once per draw. */
export function writerOf(room: Room, event: MatrixEvent, botId: string | null): { name: string; text: string } {
  const bridged = isBridged(event, botId);
  const extras = messageExtras(event.getContent(), bridged);
  const profile = extras.profile;
  const name = profile?.name ?? room.getMember(event.getSender()!)?.name ?? event.getSender()!;
  let text = textOf(event, bridged, extras);
  if (profile?.inText && profile.name && text.startsWith(`${profile.name}: `)) text = text.slice(profile.name.length + 2);
  return { name, text };
}
