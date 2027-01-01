// Messages written and not yet sent, kept sealed (vault.ts) so that they outlive the app. Each has one transaction
// ID for its whole life, so that a server that has seen it doesn't take it twice. This says what happens to them;
// sending.ts does it with the SDK, and the first screen only adds and cancels. No SDK here.

export interface Queued {
  txnId: string;
  roomId: string;
  text: string;
  at: number;
  /** Whether the chat was encrypted when this was written, where that was known. */
  encrypted?: boolean;
  replyTo?: { id: string; sender: string };
  /** Written before the account had loaded. */
  early?: boolean;
  /** When it was first handed to the server. From then on it may have arrived. */
  dispatched?: number;
  /** Why it isn't being tried again by itself. */
  failed?: string;
}

/** How long a server is trusted to remember a transaction ID. Synapse keeps them for longer than this. */
export const REMEMBERED_MILLIS = 30 * 60 * 1000;
export const UNSURE = "May already have been sent. Check the chat before sending it again.";

export interface Sender {
  /** "ok" to send now; "wait" to try later; anything else is why it never may be. */
  check: (one: Queued) => Promise<string>;
  /** Whether the server already has it. */
  arrived: (one: Queued) => boolean;
  send: (one: Queued) => Promise<void>;
  /** Whether trying again by itself can help. */
  transient: (error: unknown) => boolean;
}

export interface Keeping {
  load: () => Promise<Queued[] | undefined>;
  save: (all: Queued[]) => Promise<void>;
}

export const newTxnId = () => `samtal-${Date.now().toString(36)}-${[...crypto.getRandomValues(new Uint8Array(8))].map((b) => b.toString(16).padStart(2, "0")).join("")}`;

export class Outbox {
  private all: Queued[] = [];
  private sending = new Set<string>();
  private writing: Promise<unknown> = Promise.resolve();
  private flushing = false;
  private again = false;
  private listeners = new Set<() => void>();
  readonly loaded: Promise<void>;
  private keeping: Keeping;
  private now: () => number;

  constructor(keeping: Keeping, now: () => number = Date.now) {
    this.keeping = keeping;
    this.now = now;
    this.loaded = keeping.load().then((kept) => {
      // What was added meanwhile comes after.
      this.all = [...(Array.isArray(kept) ? kept : []), ...this.all];
      this.changed();
    });
  }

  items(roomId?: string): Queued[] {
    return roomId ? this.all.filter((one) => one.roomId === roomId) : [...this.all];
  }

  isSending(txnId: string): boolean {
    return this.sending.has(txnId);
  }

  onChange(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private changed(): void {
    for (const listener of this.listeners) listener();
  }

  private save(): Promise<unknown> {
    // One write at a time, each of what is there by then.
    this.writing = this.writing.then(() => this.loaded).then(() => this.keeping.save(this.all)).catch(() => {});
    return this.writing;
  }

  add(one: Omit<Queued, "txnId" | "at">): Promise<unknown> {
    this.all.push({ ...one, txnId: newTxnId(), at: this.now() });
    this.changed();
    return this.save();
  }

  /** Not while it is on its way. */
  cancel(txnId: string): boolean {
    if (this.sending.has(txnId)) return false;
    this.remove(txnId);
    return true;
  }

  private remove(txnId: string): void {
    this.all = this.all.filter((one) => one.txnId !== txnId);
    this.changed();
    void this.save();
  }

  /** The person's own choice, after a failure: the same ID, in case the server remembers it. */
  retry(txnId: string): void {
    const one = this.all.find((other) => other.txnId === txnId);
    if (!one) return;
    delete one.failed;
    delete one.dispatched;
    this.changed();
    void this.save();
  }

  /** Sends what can be sent, in order, a chat's later ones waiting behind one that has to wait. */
  async flush(sender: Sender): Promise<void> {
    if (this.flushing) {
      this.again = true;
      return;
    }
    this.flushing = true;
    try {
      await this.loaded;
      do {
        this.again = false;
        const held = new Set<string>();
        for (const one of [...this.all]) {
          if (!this.all.includes(one) || held.has(one.roomId)) continue;
          if (sender.arrived(one)) {
            this.remove(one.txnId);
            continue;
          }
          if (one.failed) continue;
          if (one.dispatched && this.now() - one.dispatched > REMEMBERED_MILLIS) {
            this.fail(one, UNSURE);
            continue;
          }
          // From here on it can't be cancelled: the check may be followed by the send at once.
          this.sending.add(one.txnId);
          try {
            const answer = await sender.check(one);
            if (answer === "wait") held.add(one.roomId);
            else if (answer !== "ok") this.fail(one, answer);
            else {
              one.dispatched ??= this.now();
              this.changed();
              // Written before it leaves: a launch that finds it knows it may have arrived.
              await this.save();
              await sender.send(one);
              this.sending.delete(one.txnId);
              this.remove(one.txnId);
            }
          } catch (error) {
            if (sender.transient(error)) held.add(one.roomId);
            else this.fail(one, error instanceof Error ? error.message : String(error));
          } finally {
            this.sending.delete(one.txnId);
            this.changed();
          }
        }
      } while (this.again);
    } finally {
      this.flushing = false;
    }
  }

  private fail(one: Queued, why: string): void {
    one.failed = why;
    this.changed();
    void this.save();
  }
}
