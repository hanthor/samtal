// The time under a message, in the phone's own format.
//
// `toLocaleTimeString` builds a fresh Intl.DateTimeFormat for every message drawn, and making one
// cost far more than formatting with it (measured in Node, roughly 80x). The phone's language does
// not change while the app runs, so the formatter is made once and kept; it gives the same answers
// a fresh one does, which test/time.test.mjs checks.
const timeFormat = new Intl.DateTimeFormat([], { hour: "numeric", minute: "2-digit" });

export const clockTime = (timestampMillis: number): string => timeFormat.format(timestampMillis);
