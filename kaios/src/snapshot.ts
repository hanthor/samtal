// The list as it was last shown, kept so that the next launch has something to show while the account loads.

const KEY = "samtal.list";

export interface Row {
  id: string;
  title: string;
  /** Without the text of a message that was encrypted: what is stored here is stored in the clear. */
  about: string;
}

export function remember(rows: Row[]): void {
  try {
    localStorage.setItem(KEY, JSON.stringify(rows));
  } catch {
    // Storage is full: the next launch waits for the account instead.
  }
}

export function remembered(): Row[] {
  try {
    const rows: unknown = JSON.parse(localStorage.getItem(KEY) ?? "[]");
    return Array.isArray(rows) ? (rows as Row[]) : [];
  } catch {
    return [];
  }
}
