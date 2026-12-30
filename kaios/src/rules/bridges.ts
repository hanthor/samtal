// BRG-1 to BRG-3, BRG-6 and BRG-7. The same rules as Bridges.kt, SendStatus.kt and BridgedMessages.kt.

type Json = Record<string, unknown>;

export const BRIDGE_EVENT_TYPES = ["m.bridge", "uk.half-shot.bridge"];
export const SEND_STATUS_TYPE = "com.beeper.message_send_status";

const PROTOCOL_IDS: Record<string, string> = {
  discordgo: "discord",
  slackgo: "slack",
  telegramgo: "telegram",
  gmessages: "googlemessages",
};
const PROTOCOL_NAMES: Record<string, string> = {
  whatsapp: "WhatsApp",
  googlechat: "Google Chat",
  googlemessages: "Google Messages",
  imessage: "iMessage",
  irc: "IRC",
  linkedin: "LinkedIn",
  xmpp: "XMPP",
  sms: "SMS",
};

export interface Bridge {
  id: string;
  name: string;
  botId: string | null;
  roomType: string | null;
  channel: string | null;
  title: string | null;
  fromBot: boolean;
  login: string | null;
  avatarUrl: string | null;
}

const object = (value: unknown): Json | null =>
  typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Json) : null;
const string = (value: unknown): string | null => (typeof value === "string" && value.trim() ? value : null);
const short = (value: unknown) => string(value)?.trim().slice(0, 40) ?? null;
const mxc = (value: unknown) => (typeof value === "string" && value.startsWith("mxc://") ? value : null);

export function parseBridge(content: unknown, sender: string | null): Bridge | null {
  const state = object(content);
  const protocol = object(state?.protocol);
  if (!state || !protocol) return null;
  const named = short(protocol.displayname);
  const raw = (short(protocol.id) ?? named)?.toLowerCase();
  if (!raw) return null;
  const id = PROTOCOL_IDS[raw] ?? raw;
  const channel = object(state.channel);
  const bot = typeof state.bridgebot === "string" && state.bridgebot.startsWith("@") ? state.bridgebot : null;
  return {
    id,
    name: named ?? PROTOCOL_NAMES[id] ?? id.charAt(0).toUpperCase() + id.slice(1),
    botId: bot,
    roomType: string(state["com.beeper.room_type.v2"]) ?? string(state["com.beeper.room_type"]),
    channel: string(channel?.id),
    title: short(channel?.displayname),
    fromBot: sender !== null && sender === state.bridgebot,
    login: string(channel?.["fi.mau.receiver"]),
    avatarUrl: mxc(protocol.avatar_url),
  };
}

const BEEPER_BRIDGES = ":beeper.local";

export function saysDirect(bridge: Pick<Bridge, "fromBot" | "botId">, userId: string, beeper: boolean): boolean {
  return beeper && bridge.fromBot && !!bridge.botId?.endsWith(BEEPER_BRIDGES) && userId.endsWith(BEEPER_BRIDGES);
}

export function fromBridge(sender: string, botId: string | null): boolean {
  if (!botId?.includes(":")) return false;
  const server = (id: string) => (id.includes(":") ? id.slice(id.indexOf(":") + 1) : "");
  return sender === botId || server(sender) === server(botId);
}

export type Delivery = "Unconfirmed" | "Delivered" | "Failed";

export interface RoomEvent {
  type: string;
  sender: string;
  origin_server_ts: number;
  content: Json;
}

export function parseSendStatuses(events: RoomEvent[], botId: string): Record<string, Delivery> {
  const reports = new Map<string, { delivery: Delivery; at: number }>();
  for (const event of events) {
    if (event.type !== SEND_STATUS_TYPE || event.sender !== botId) continue;
    const target = string(object(event.content["m.relates_to"])?.event_id);
    if (!target) continue;
    const { status, delivered_to_users: to } = event.content;
    const delivery: Delivery =
      status === "FAIL_RETRIABLE" || status === "FAIL_PERMANENT"
        ? "Failed"
        : status === "SUCCESS" && Array.isArray(to) && to.length > 0
          ? "Delivered"
          : "Unconfirmed";
    const known = reports.get(target);
    if (!known || event.origin_server_ts >= known.at) reports.set(target, { delivery, at: event.origin_server_ts });
  }
  return Object.fromEntries([...reports].map(([id, report]) => [id, report.delivery]));
}

export interface Extras {
  profile: { id: string; name: string | null; avatar: string | null; inText: boolean } | null;
  videoCall: boolean | null;
  viewLimit: { times: number | null; millis: number | null } | null;
  unfetchedType: string | null;
  previewUrls: string[] | null;
}

/** What a message says beyond Matrix, as far as it may be believed: apart from previews, only from the bridge. */
export function messageExtras(content: Json, bridged: boolean): Extras {
  const latest = object(content["m.new_content"]) ?? content;
  const previews = latest["com.beeper.linkpreviews"];
  const extras: Extras = {
    profile: null,
    videoCall: null,
    viewLimit: null,
    unfetchedType: null,
    previewUrls: Array.isArray(previews)
      ? previews.flatMap((entry) => {
          const preview = object(entry);
          const url = [preview?.matched_url, preview?.["og:url"]].find(
            (value): value is string => typeof value === "string" && /^https?:\/\//i.test(value.trim()),
          );
          return url && (string(preview!["og:title"]) || string(preview!["og:description"])) ? [url.trim()] : [];
        })
      : null,
  };
  if (!bridged) return extras;
  const profile = object(latest["com.beeper.per_message_profile"]);
  if (profile) {
    const name = string(profile.displayname)?.trim().replace(/\s+/g, " ").slice(0, 100) ?? null;
    const id = string(profile.id)?.trim() ?? name;
    if (id) extras.profile = { id, name, avatar: mxc(profile.avatar_url), inText: profile.has_fallback === true };
  }
  const action = object(latest["com.beeper.action_message"]);
  if (action?.type === "call") extras.videoCall = action.call_type === "video";
  const limit = object(latest["com.beeper.view_limited"]);
  if (limit?.type === "count" && Number(limit.count) > 0) extras.viewLimit = { times: Number(limit.count), millis: null };
  if (limit?.type === "time" && Number(limit.time) > 0) extras.viewLimit = { times: null, millis: Number(limit.time) };
  extras.unfetchedType = string(object(latest["com.beeper.unresolved_media"])?.media_type);
  return extras;
}
