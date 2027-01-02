// The one recording that plays at a time.

import type { MatrixClient } from "matrix-js-sdk";

import { clock, fetchAudio, type Media } from "./media.ts";

const audio = new Audio();
let id: string | undefined;
let loading = false;
let problem = "";
let changed = () => {};
const SPEEDS = [1, 1.5, 2];
/** Kept from one recording to the next. */
let speed = 1;
const BACK_SECONDS = 10;

/** The next speed, for this recording and those after it. */
export function faster(): number {
  speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.length];
  // The default one too, which loading another file goes back to.
  audio.playbackRate = audio.defaultPlaybackRate = speed;
  changed();
  return speed;
}

/** A few seconds of the recording again; false when it isn't the one at hand. */
export function rewind(eventId: string): boolean {
  if (eventId !== id || loading || !audio.src) return false;
  audio.currentTime = Math.max(0, audio.currentTime - BACK_SECONDS);
  changed();
  return true;
}

export const playing = (eventId: string) => eventId === id && !loading && !audio.paused;

/** The line under a recording: what OK did with it. */
export function playerLine(eventId: string): string {
  if (eventId !== id) return "";
  if (problem) return problem;
  if (loading) return "Loading…";
  const length = Number.isFinite(audio.duration) ? ` / ${clock(audio.duration)}` : "";
  return `${audio.paused ? "Paused" : "▶ Playing"} ${clock(audio.currentTime)}${length} · ◀ −10 s · ${speed}× ▶`;
}

export function onPlayer(listener: () => void): void {
  changed = listener;
}

for (const type of ["timeupdate", "play", "pause", "ended", "ratechange"]) audio.addEventListener(type, () => changed());

export function stop(): void {
  audio.pause();
  if (audio.src) URL.revokeObjectURL(audio.src);
  audio.removeAttribute("src");
  id = undefined;
  loading = false;
  problem = "";
}

export async function toggle(client: MatrixClient, eventId: string, media: Media): Promise<void> {
  if (eventId === id && loading) return;
  if (eventId !== id || !audio.src) {
    stop();
    id = eventId;
    loading = true;
    changed();
    try {
      const blob = await fetchAudio(client, media);
      // Another recording, or another screen, while this one was on its way.
      if (id !== eventId) return;
      audio.src = URL.createObjectURL(blob);
      loading = false;
    } catch (error) {
      if (id !== eventId) return;
      loading = false;
      problem = error instanceof Error ? error.message : String(error);
      return changed();
    }
  } else if (!audio.paused) {
    return audio.pause();
  }
  problem = "";
  await audio.play().catch((error: Error) => {
    // A slow download can outlast the key press that allows sound.
    problem = error.name === "NotAllowedError" ? "Press Play again." : "This phone can't play it.";
  });
  changed();
}
