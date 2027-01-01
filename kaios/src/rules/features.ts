// BRG-5 and MSG-4: what may be done with a message. The same rules as RoomFeatures.kt and actionsFor in
// MessageActions.kt.

type Json = Record<string, unknown>;

export const ROOM_FEATURES_TYPE = "com.beeper.room_features";

const object = (value: unknown): Json => (typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Json) : {});
const integer = (value: unknown): number => (typeof value === "number" && Number.isFinite(value) ? Math.trunc(value) : 0);
const positive = (value: unknown): number | null => (integer(value) > 0 ? integer(value) : null);
const baseType = (mimeType: string) => mimeType.split(";")[0].trim().toLowerCase();
const bare = (emoji: string) => emoji.replaceAll("\uFE0F", "");

export interface RoomFeatures {
  canReply: boolean;
  canReact: boolean;
  canPoll: boolean;
  canSendLocation: boolean;
  allowedReactions: string[] | null;
  maxTextLength: number | null;
  canEdit(ageMillis: number, edited: boolean): boolean;
  canDelete(ageMillis: number): boolean;
  reactionKey(key: string): string | null;
  attachmentKind(mimeType: string): string;
  checkFile(kind: string, mimeType: string, size: number): "ok" | "unsupported" | "tooLarge";
  /** The most a file of this kind may be: bytes, pixels and seconds. */
  fileLimits(kind: string): { size: number | null; width: number | null; height: number | null; seconds: number | null };
}

/** Null when the content is empty or absent: nothing is held back then. A level above 0 is support. */
export function parseRoomFeatures(value: unknown): RoomFeatures | null {
  const content = object(value);
  if (!Object.keys(content).length) return null;
  const level = (name: string) => integer(content[name]) > 0;
  const editMaxAge = positive(content.edit_max_age);
  const editMaxCount = positive(content.edit_max_count);
  const deleteMaxAge = positive(content.delete_max_age);
  const allowed = Array.isArray(content.allowed_reactions)
    ? content.allowed_reactions.filter((one): one is string => typeof one === "string" && one !== "")
    : null;
  const files = object(content.file);
  const within = (ageMillis: number, maxSeconds: number | null) => maxSeconds === null || Math.trunc(ageMillis / 1000) <= maxSeconds;
  const canReact = level("reaction");
  return {
    canReply: level("reply"),
    canReact,
    canPoll: level("poll"),
    canSendLocation: level("location_message"),
    allowedReactions: allowed,
    maxTextLength: positive(content.max_text_length),
    canEdit: (ageMillis, edited) => level("edit") && within(ageMillis, editMaxAge) && !(edited && editMaxCount === 1),
    canDelete: (ageMillis) => level("delete") && within(ageMillis, deleteMaxAge),
    reactionKey: (key) =>
      !canReact ? null : allowed === null ? key : (allowed.find((one) => bare(one) === bare(key)) ?? null),
    attachmentKind: (mimeType) => {
      if (baseType(mimeType) === "image/gif" && "fi.mau.gif" in files) return "fi.mau.gif";
      if (mimeType.startsWith("image/")) return "m.image";
      return mimeType.startsWith("video/") ? "m.video" : "m.file";
    },
    fileLimits: (kind) => {
      const one = object(files[kind]);
      return {
        size: positive(one.max_size),
        width: positive(one.max_width),
        height: positive(one.max_height),
        seconds: positive(one.max_duration),
      };
    },
    checkFile: (kind, mimeType, size) => {
      if (!(kind in files)) return "unsupported";
      const features = object(files[kind]);
      const types = Object.entries(object(features.mime_types));
      const wanted = baseType(mimeType);
      let support: number | undefined;
      for (const pattern of [wanted, `${wanted.split("/")[0]}/*`, "*/*"]) {
        const levels = types.filter(([type]) => baseType(type) === pattern).map(([, one]) => integer(one));
        if (levels.length) {
          support = Math.max(...levels);
          break;
        }
      }
      const most = positive(features.max_size);
      if (support === undefined || support <= 0) return "unsupported";
      return most !== null && size > most ? "tooLarge" : "ok";
    },
  };
}

export interface MessageFacts {
  own: boolean;
  deleted: boolean;
  /** Not decrypted. */
  unreadable: boolean;
  call: boolean;
  /** The server has it; false while it is being sent or when sending failed. */
  onServer: boolean;
  text: string;
  attachment: boolean;
  viewOnce: boolean;
  /** Text of the account's own that a replacement can change. */
  editable: boolean;
  edited: boolean;
  ageMillis: number;
}

export interface Actions {
  reply: boolean;
  copy: boolean;
  edit: boolean;
  delete: boolean;
  forward: boolean;
  react: boolean;
}

export function messageActions(message: MessageFacts, features: RoomFeatures | null): Actions {
  const { own, deleted, unreadable, call, onServer, text, attachment, viewOnce, editable, edited, ageMillis } = message;
  const readable = !deleted && !unreadable && !call;
  const words = text.trim() !== "";
  return {
    reply: readable && onServer && (features?.canReply ?? true),
    copy: readable && words,
    edit: readable && own && editable && !attachment && (!onServer || (features?.canEdit(ageMillis, edited) ?? true)),
    // What never reached the server can be taken back whatever the network says.
    delete: own && !deleted && !call && (!onServer || (features?.canDelete(ageMillis) ?? true)),
    forward: readable && onServer && !viewOnce && (words || attachment),
    react: readable && onServer && (features?.canReact ?? true),
  };
}

/** The Android app's quick reactions (MessageMenu.kt), then some more for the further pages of the picker. */
const QUICK = ["👍", "❤️", "😂", "😮", "😢", "😡", "👎"];
const MORE = ["🎉", "🙏", "🔥", "👏", "😍", "🤔", "😅", "🙌", "💯", "✅", "👀", "😊", "🤣", "😘", "😭", "🥳", "💪", "🤝", "✨", "😎"];

/** What the picker offers: where the network takes only some, those, the usual ones first. */
export function reactionChoices(allowed: string[] | null): string[] {
  if (!allowed) return [...QUICK, ...MORE];
  const usual = QUICK.flatMap((emoji) => allowed.find((one) => bare(one) === bare(emoji)) ?? []);
  return [...new Set([...usual, ...allowed])];
}

/** A reply's plain-text fallback, which older senders put in front: lines starting "> " and a blank one. */
export function withoutReplyFallback(body: string): string {
  const lines = body.split("\n");
  if (!/^> (\* )?<@[^>]+>/.test(lines[0])) return body;
  let at = 0;
  while (at < lines.length && (lines[at] === ">" || lines[at].startsWith("> "))) at++;
  if (lines[at] === "") at++;
  return lines.slice(at).join("\n");
}
