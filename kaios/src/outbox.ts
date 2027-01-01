// Messages written and not yet sent, kept sealed (vault.ts) so that they outlive the app. Each has one transaction
// ID for its whole life, so that a server that has seen it doesn't take it twice. This says what happens to them;
// sending.ts does it with the SDK, and the first screen only adds and cancels. No SDK here.

import type { EncryptedFile } from "./rules/files.ts";

export interface Attachment {
  kind: "image" | "voice";
  mimetype: string;
  size: number;
  width?: number;
  height?: number;
  /** In milliseconds, with the loudness along it from 0 to 1024 (MSC3246). */
  duration?: number;
  waveform?: number[];
}

/** An address in the clear, or the encrypted file's, with what opens it. */
export interface Upload {
  url?: string;
  file?: EncryptedFile;
}

export interface Queued {
  txnId: string;
  roomId: string;
  text: string;
  at: number;
  /** Whether the chat was encrypted when this was written, where that was known. */
  encrypted?: boolean;
  /** A photo or recording; its bytes are kept sealed beside the outbox, under the transaction ID. */
  media?: Attachment;
  /** Where the file is on the server, once it is there: a send that is tried again names the same one. */
  uploaded?: Upload;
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
export const GONE = "The file is no longer on this phone.";
export const UNSURE = "May already have been sent. Check the chat before sending it again.";

export interface Sender {
  /** "ok" to send now; "wait" to try later; anything else is why it never may be. */
  check: (one: Queued) => Promise<string>;
  /** Whether the server already has it. */
  arrived: (one: Queued) => boolean;
  send: (one: Queued) => Promise<void>;
  /** Whether trying again by itself can help. */
  transient: (error: unknown) => boolean;
  /** Puts a photo or recording on the server, encrypted where the chat is. */
  upload?: (one: Queued, bytes: Uint8Array<ArrayBuffer>, abort: AbortController, progress: (fraction: number) => void) => Promise<Upload>;
  /** Whether what was uploaded can no longer be used: it is in the clear, and the chat is encrypted now. */
  stale?: (one: Queued) => boolean;
}

export interface Keeping {
  load: () => Promise<Queued[] | undefined>;
  save: (all: Queued[]) => Promise<void>;
  /** Where the files are kept. */
  blobs?: {
    put: (txnId: string, bytes: Uint8Array<ArrayBuffer>) => Promise<void>;
    get: (txnId: string) => Promise<Uint8Array<ArrayBuffer> | undefined>;
    delete: (txnId: string) => Promise<void>;
    ids: () => Promise<string[]>;
  };
}

export const newTxnId = () => `samtal-${Date.now().toString(36)}-${[...crypto.getRandomValues(new Uint8Array(8))].map((b) => b.toString(16).padStart(2, "0")).join("")}`;

export class Outbox {
  private all: Queued[] = [];
  private sending = new Set<string>();
  private writing: Promise<unknown> = Promise.resolve();
  private flushing = false;
  /** The one file that is on its way up. */
  private uploading?: { txnId: string; abort: AbortController; percent: number };
  private again = false;
  private listeners = new Set<() => void>();
  readonly loaded: Promise<void>;
  /** Files without a message are cleared before any new one is kept. */
  private swept: Promise<void> = Promise.resolve();
  private keeping: Keeping;
  private now: () => number;

  constructor(keeping: Keeping, now: () => number = Date.now) {
    this.keeping = keeping;
    this.now = now;
    this.loaded = keeping.load().then((kept) => {
      // What was added meanwhile comes after.
      this.all = [...(Array.isArray(kept) ? kept : []), ...this.all];
      this.changed();
      // A file whose message never got written down, or was taken off just before the app ended.
      if (Array.isArray(kept)) this.swept = this.sweep();
    });
  }

  private async sweep(): Promise<void> {
    const ids = (await this.keeping.blobs?.ids().catch(() => [])) ?? [];
    for (const id of ids) {
      if (!this.all.some((one) => one.txnId === id)) await this.keeping.blobs!.delete(id).catch(() => {});
    }
  }

  /** How far a file has got, in per cent; undefined when it isn't on its way. */
  progress(txnId: string): number | undefined {
    return this.uploading?.txnId === txnId ? this.uploading.percent : undefined;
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

  /** With a file, it fails when the file can't be kept, and then nothing is queued. */
  add(one: Omit<Queued, "txnId" | "at">, bytes?: Uint8Array<ArrayBuffer>): Promise<unknown> {
    const queued = { ...one, txnId: newTxnId(), at: this.now() };
    const push = () => {
      this.all.push(queued);
      this.changed();
      return this.save();
    };
    if (!bytes) return push();
    // The file first, so that no message is ever written down without it.
    return this.loaded.then(() => this.swept).then(() => this.keeping.blobs!.put(queued.txnId, bytes)).then(push);
  }

  /** Not while it is on its way. */
  cancel(txnId: string): boolean {
    if (this.sending.has(txnId)) return false;
    if (this.uploading?.txnId === txnId) this.uploading.abort.abort();
    this.remove(txnId);
    return true;
  }

  private remove(txnId: string): void {
    const media = this.all.some((one) => one.txnId === txnId && one.media);
    this.all = this.all.filter((one) => one.txnId !== txnId);
    this.changed();
    void this.save().then(() => (media ? this.keeping.blobs?.delete(txnId).catch(() => {}) : undefined));
  }

  /** Beside the queue, so that a slow file holds up its own chat only. */
  private async upload(one: Queued, sender: Sender): Promise<void> {
    const mine = (this.uploading = { txnId: one.txnId, abort: new AbortController(), percent: 0 });
    let settled = false;
    try {
      const answer = await sender.check(one);
      if (!this.all.includes(one) || answer === "wait") return;
      if (answer !== "ok") return this.fail(one, answer);
      const bytes = await this.keeping.blobs?.get(one.txnId);
      if (!bytes) return this.fail(one, GONE);
      this.changed();
      const uploaded = await sender.upload!(one, bytes, mine.abort, (fraction) => {
        // In steps, as each one redraws the chat.
        const percent = Math.min(100, Math.floor(fraction * 10) * 10);
        if (percent === mine.percent) return;
        mine.percent = percent;
        this.changed();
      });
      if (!this.all.includes(one)) return;
      one.uploaded = uploaded;
      await this.save();
      settled = true;
    } catch (error) {
      if (this.all.includes(one) && !sender.transient(error)) this.fail(one, error instanceof Error ? error.message : String(error));
    } finally {
      this.uploading = undefined;
      this.changed();
      // What was waiting behind it, or for the upload's turn. After a failure that may pass, the next try is later.
      if (settled || !this.all.includes(one) || one.failed) void this.flush(sender);
    }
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
          if (one.uploaded && sender.stale?.(one)) delete one.uploaded;
          if (one.media && !one.uploaded) {
            held.add(one.roomId);
            if (!this.uploading) void this.upload(one, sender);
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
