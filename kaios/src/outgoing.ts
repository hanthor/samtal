// What a photo or recording is sent as. No SDK here, so that Node can test it.

import type { Queued } from "./outbox.ts";

/** MSC3245's marker, which is also the name the bridges' limits give voice messages. */
export const VOICE = "org.matrix.msc3245.voice";

export const featureKind = (kind: "image" | "voice") => (kind === "image" ? "m.image" : VOICE);

const extension = (mimetype: string) => (mimetype.includes("ogg") ? "ogg" : mimetype.includes("webm") ? "webm" : mimetype.includes("mp4") ? "m4a" : "jpg");

/** The loudness of a recording as MSC3246 has it: at most `most` steps from 0 to 1024, each the loudest it covers. */
export function waveform(peaks: number[], most = 100): number[] {
  const steps = Math.min(most, peaks.length);
  return Array.from({ length: steps }, (_, i) => {
    const from = Math.floor((i * peaks.length) / steps);
    const to = Math.floor(((i + 1) * peaks.length) / steps);
    return Math.round(Math.min(1, Math.max(0, ...peaks.slice(from, to))) * 1024);
  });
}

export function mediaContent(one: Queued): Record<string, unknown> {
  const media = one.media!;
  const address = one.uploaded!.file ? { file: one.uploaded!.file } : { url: one.uploaded!.url };
  const info = { mimetype: media.mimetype, size: media.size };
  if (media.kind === "image") {
    return { msgtype: "m.image", body: "photo.jpg", info: { ...info, w: media.width, h: media.height }, ...address };
  }
  // As Samtal for Android sends them (MSC3245, with MSC3246's waveform).
  return {
    msgtype: "m.audio",
    body: `Voice message.${extension(media.mimetype)}`,
    info: { ...info, duration: media.duration },
    "org.matrix.msc1767.audio": { duration: media.duration, waveform: media.waveform ?? [] },
    [VOICE]: {},
    ...address,
  };
}
