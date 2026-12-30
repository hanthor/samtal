// BPR-5 and LBL-1: which chats are archived, pinned, labelled or hidden. The same rules as RoomMarks.kt.

export const LABELS_EVENT_TYPE = "dev.send.labels";
export const INBOX_DONE_EVENT_TYPE = "com.beeper.inbox.done";

// Below this a time is not one: taking the marker back leaves such a value.
const EARLIEST_DONE_MILLIS = 1_000_000_000_000;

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
