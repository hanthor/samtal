// Photos and voice messages: which message has one, and getting it from the server.

import type { MatrixClient, MatrixEvent } from "matrix-js-sdk";

import { messageExtras } from "./rules/bridges.ts";
import { decryptFile, type EncryptedFile } from "./rules/files.ts";

/** The whole file is held in memory to be opened, and a flip phone has little. */
const MAX_BYTES = 12 * 1024 * 1024;
/** A picture takes four bytes a pixel once shown, whatever its size as a file. */
const MAX_PIXELS = 24_000_000;

interface Source {
  url?: string;
  file?: EncryptedFile;
  mimetype?: string;
  size?: number;
}

export interface Media {
  kind: "image" | "audio";
  source: Source;
  thumbnail?: Source;
  pixels: number;
}

/** The photo, sticker or recording of a message; undefined for one that isn't to be opened here. */
export function mediaOf(event: MatrixEvent, bridged: boolean): Media | undefined {
  if (event.isRedacted() || event.isDecryptionFailure()) return;
  const content = event.getContent();
  const extras = messageExtras(content, bridged);
  // BRG-8: view-once media opens only where its view can be counted. BRG-7: unfetched media isn't there yet.
  if (extras.viewLimit || extras.unfetchedType) return;
  const kind =
    event.getType() === "m.sticker" || content.msgtype === "m.image" ? "image"
    : content.msgtype === "m.audio" ? "audio"
    : undefined;
  if (!kind || !(content.url || content.file?.url)) return;
  const info = content.info ?? {};
  const small = info.thumbnail_url || info.thumbnail_file;
  return {
    kind,
    source: { url: content.url, file: content.file, mimetype: info.mimetype, size: info.size },
    thumbnail: small
      ? { url: info.thumbnail_url, file: info.thumbnail_file, mimetype: info.thumbnail_info?.mimetype }
      : undefined,
    pixels: (info.w ?? 0) * (info.h ?? 0),
  };
}

async function download(client: MatrixClient, source: Source, size?: [number, number]): Promise<Blob> {
  const mxc = source.file?.url ?? source.url!;
  // The last argument asks for the authenticated address: servers no longer give media to anyone.
  const url = client.mxcUrlToHttp(mxc, size?.[0], size?.[1], size && "scale", false, true, true);
  if (!url) throw new Error("This message has no file to open.");
  const response = await fetch(url, { headers: { Authorization: `Bearer ${client.getAccessToken()}` } });
  if (!response.ok) throw new Error(`The server didn't give the file (${response.status}).`);
  const tooLarge = new Error("Too large to open on this phone.");
  if (Number(response.headers.get("Content-Length")) > MAX_BYTES) throw tooLarge;
  let bytes = new Uint8Array(await response.arrayBuffer());
  if (bytes.length > MAX_BYTES) throw tooLarge;
  if (source.file) bytes = await decryptFile(bytes, source.file);
  const type = source.mimetype ?? response.headers.get("Content-Type") ?? "";
  return new Blob([bytes], { type: /^(image|audio)\//.test(type) ? type : "" });
}

export async function fetchImage(client: MatrixClient, media: Media): Promise<Blob> {
  const screen: [number, number] = [240 * devicePixelRatio, 320 * devicePixelRatio].map(Math.round) as [number, number];
  // The sender's small copy, or else the server's, which it can only make of what it can read.
  if (media.thumbnail) return download(client, media.thumbnail);
  if (!media.source.file) {
    try {
      return await download(client, media.source, screen);
    } catch {
      // Some pictures have no thumbnail: the picture itself, then.
    }
  }
  if ((media.source.size ?? 0) > MAX_BYTES || media.pixels > MAX_PIXELS) throw new Error("Too large to open on this phone.");
  return download(client, media.source);
}

export async function fetchAudio(client: MatrixClient, media: Media): Promise<Blob> {
  if ((media.source.size ?? 0) > MAX_BYTES) throw new Error("Too large to open on this phone.");
  return download(client, media.source);
}

export function clock(seconds: number): string {
  const whole = Math.max(0, Math.round(seconds));
  return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, "0")}`;
}
