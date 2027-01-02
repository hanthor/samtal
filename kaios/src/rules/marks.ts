// BPR-5 and LBL-1: which chats are archived, pinned, labelled or hidden. The same rules as RoomMarks.kt.

export const LABELS_EVENT_TYPE = "dev.send.labels";
export const INBOX_DONE_EVENT_TYPE = "com.beeper.inbox.done";

// Below this a time is not one: taking the marker back leaves such a value.
const EARLIEST_DONE_MILLIS = 1_000_000_000_000;

export const MUTE_EVENT_TYPE = "com.beeper.mute";

export interface Alert {
  /** The room's tags, by name. */
  tags: string[];
  /** The content of `dev.send.labels`. */
  labelSettings?: { labels?: Record<string, { notifications?: string }> };
  /** The content of the room's `com.beeper.mute`. */
  mute?: { muted_until?: unknown };
  /** Whether the message mentions the account; null when that isn't known. */
  mention: boolean | null;
  now: number;
}

/** NTF-1 and LBL-1: whether the network's mute and the chat's labels let a message notify. The strictest counts. */
export function allowNotification({ tags, labelSettings, mute, mention, now }: Alert): boolean {
  const until = Number(mute?.muted_until ?? 0);
  if (until === -1 || until > now) return false;
  return tags.every((tag) => {
    const level = tag.startsWith("u.") ? labelSettings?.labels?.[tag]?.notifications : undefined;
    return level !== "off" && (level !== "mentions" || mention !== false);
  });
}

/** A chat snoozed in Samtal (its entry in `dev.send.chats`): away until then, or until a newer message. */
export function snoozed(
  entry: { hidden_until?: unknown; hidden_after?: unknown; hidden_keep?: unknown } | undefined,
  lastTimestampMillis: number,
  now: number,
): boolean {
  const until = Number(entry?.hidden_until ?? 0);
  return now < until && (entry!.hidden_keep === true || lastTimestampMillis <= Number(entry!.hidden_after ?? 0));
}

export interface Marks {
  /** The room's tags, by name. */
  tags: string[];
  /** The content of `dev.send.labels`. */
  labelSettings?: { labels?: Record<string, { hidden?: boolean }> };
  /** The content of Beeper's done marker; only given for a Beeper account. */
  done?: { at_ts?: unknown };
  lastTimestampMillis: number;
}

export function conversationState({ tags, labelSettings, done, lastTimestampMillis }: Marks) {
  const at = Number(done?.at_ts ?? 0);
  const isDone = at >= EARLIEST_DONE_MILLIS && at >= lastTimestampMillis;
  const labels = tags.filter((tag) => tag.startsWith("u.")).sort();
  return {
    archived: isDone || tags.includes("m.lowpriority"),
    pinned: tags.includes("m.favourite") && !isDone,
    labels,
    hidden: labels.some((label) => labelSettings?.labels?.[label]?.hidden === true),
  };
}
