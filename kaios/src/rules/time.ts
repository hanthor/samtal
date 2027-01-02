// The time under a message, in the phone's own format.
//
// `toLocaleTimeString` and `toLocaleDateString` build a fresh Intl.DateTimeFormat for every
// message or chat row drawn, and making one costs far more than formatting with it (measured in
// Node, roughly 80x for the time; a 40-row list's dates went 4.7ms to 0.3ms kept). The phone's
// language does not change while the app runs, so each formatter is made once and kept; they give
// the same answers fresh ones do, which test/time.test.mjs checks.
const timeFormat = new Intl.DateTimeFormat([], { hour: "numeric", minute: "2-digit" });
const weekdayFormat = new Intl.DateTimeFormat([], { weekday: "short" });
const dateFormat = new Intl.DateTimeFormat([], { month: "short", day: "numeric" });

export const clockTime = (timestampMillis: number): string => timeFormat.format(timestampMillis);
export const weekdayShort = (timestampMillis: number): string => weekdayFormat.format(timestampMillis);
export const dateShort = (timestampMillis: number): string => dateFormat.format(timestampMillis);
