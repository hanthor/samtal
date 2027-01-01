// What is typed and not sent, by chat: across screens, from the first screen to the app's, and across launches, kept
// sealed like the saved chats (vault.ts). No SDK here.

export interface Draft {
  text: string;
  /** When it was last changed. */
  at: number;
}

export type Kept = [string, Draft][];

export interface Keeping {
  load: () => Promise<Kept | undefined>;
  save: (all: Kept) => Promise<void>;
}

/** Not at every letter: sealing and writing costs a weak processor something. */
const LATER_MILLIS = 500;

export class Drafts {
  private all = new Map<string, Draft>();
  /** Changed or cleared since the launch, which what was kept must not undo. */
  private touched = new Set<string>();
  private keeping?: Keeping;
  private loading: Promise<void> = Promise.resolve();
  private timer?: ReturnType<typeof setTimeout>;
  private writing: Promise<unknown> = Promise.resolve();

  /** Reads what was kept, and keeps from now on. */
  open(keeping: Keeping): Promise<void> {
    if (this.keeping) return this.loading;
    this.keeping = keeping;
    return (this.loading = keeping.load().then(
      (kept) => {
        for (const [roomId, draft] of kept ?? []) if (!this.touched.has(roomId)) this.all.set(roomId, draft);
      },
      () => {},
    ));
  }

  get(roomId: string): string | undefined {
    return this.all.get(roomId)?.text;
  }

  /** The draft of a chat that has one worth showing. */
  of(roomId: string): Draft | undefined {
    return this.all.get(roomId);
  }

  set(roomId: string, text: string): void {
    if (!text.trim()) return this.delete(roomId);
    if (this.all.get(roomId)?.text === text) return;
    this.touched.add(roomId);
    this.all.set(roomId, { text, at: Date.now() });
    this.soon();
  }

  delete(roomId: string): void {
    this.touched.add(roomId);
    if (this.all.delete(roomId)) this.soon();
  }

  private soon(): void {
    this.timer ??= setTimeout(() => void this.flush(), LATER_MILLIS);
  }

  /** Writes what has changed, for an app that is being put away. */
  flush(): Promise<unknown> {
    if (this.timer === undefined) return this.writing;
    clearTimeout(this.timer);
    this.timer = undefined;
    return (this.writing = this.writing
      .then(() => this.loading)
      .then(() => this.keeping?.save([...this.all]))
      .catch(() => {}));
  }
}
