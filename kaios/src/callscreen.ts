// The screen of a voice call. It knows nothing of Matrix, so that calls of another kind can use it too.

import { cover, el, type Screen } from "./ui.ts";

export interface VoiceCall {
  readonly phase: "calling" | "ringing" | "connecting" | "connected" | "ended";
  /** What became of it, once it has ended. */
  readonly outcome: string;
  /** The other person's voice, once it is there. */
  readonly sound?: MediaStream;
  readonly muted: boolean;
  answer(): void;
  /** Ends it, or declines one that rings. */
  hangUp(): void;
  mute(muted: boolean): Promise<void>;
  changed?: () => void;
}

/** How long what became of the call stays to be read. */
const OUTCOME_MS = 2500;

const clock = (seconds: number) => `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;

export function callScreen(call: VoiceCall, name: string): void {
  const status = el("p", { className: "status" });
  const voice = el("audio", { autoplay: true });
  // Off the screens: taken out of the page and put back, as they are at each redraw, it would stop.
  document.body.append(voice);
  let since: number | undefined;
  let phase: VoiceCall["phase"] | undefined;
  let quiet: (() => void) | undefined;
  let silenced = false;
  const awake = stayAwake();

  const tell = () => {
    const { phase } = call;
    status.textContent =
      phase === "connected" ? `${clock(Math.floor((Date.now() - since!) / 1000))}${call.muted ? " · Muted" : ""}`
      : phase === "ended" ? call.outcome
      : phase === "ringing" ? "Incoming voice call"
      : phase === "calling" ? "Calling…"
      : "Connecting…";
  };
  const hangUp = () => call.hangUp();
  const answer = () => call.answer();

  const screen = (): Screen => {
    const ringing = call.phase === "ringing";
    const ended = call.phase === "ended";
    return {
      title: "Voice call",
      left: ringing ? { label: "Decline", run: hangUp } : undefined,
      ok: ringing ? { label: "Answer", run: answer } : ended ? undefined : { label: "Hang up", run: hangUp },
      right: call.phase === "connected" ? { label: call.muted ? "Unmute" : "Mute", run: () => void call.mute(!call.muted) } : undefined,
      call: ringing ? answer : () => {},
      hangUp,
      // Back only stops the ringing: left to the system it would close the app, and the call with it.
      back: () => {
        if (call.phase !== "ringing") return;
        silenced = true;
        quiet?.();
        quiet = undefined;
      },
      render: (root) => root.append(el("div", { className: "call" }, el("h1", {}, name), status)),
    };
  };

  const update = () => {
    if (phase === "ended") return;
    if (call.phase === "connected") since ??= Date.now();
    if (call.sound && voice.srcObject !== call.sound) {
      voice.srcObject = call.sound;
      voice.play().catch(() => {});
    }
    if (call.phase !== phase) {
      phase = call.phase;
      quiet?.();
      quiet = phase === "ringing" && !silenced ? ring() : phase === "calling" ? ringback() : undefined;
    }
    tell();
    cover(screen());
    if (phase !== "ended") return;
    clearInterval(ticking);
    call.changed = undefined;
    voice.srcObject = null;
    voice.remove();
    awake();
    setTimeout(() => cover(), OUTCOME_MS);
  };
  const ticking = setInterval(tell, 1000);
  call.changed = update;
  update();
}

/** Keeps the phone's processor running with the screen off. Only KaiOS has this. */
function stayAwake(): () => void {
  const phone = (navigator as { b2g?: { requestWakeLock?(topic: string): { unlock(): void } } }).b2g;
  const lock = phone?.requestWakeLock?.("cpu");
  return () => lock?.unlock();
}

/** Two notes, over and over, and the vibration. */
function ring(): () => void {
  const shake = () => navigator.vibrate?.([400, 200, 400]);
  shake();
  const shaking = setInterval(shake, 2000);
  const silent = tones([440, 554], [0, 0.4, 0.8, 1.2], 0.35, 2, 0.5);
  return () => {
    clearInterval(shaking);
    navigator.vibrate?.(0);
    silent();
  };
}

/** What the caller hears meanwhile, as on any phone. */
const ringback = () => tones([440, 480], [0], 2, 6, 0.08);

function tones(frequencies: number[], starts: number[], length: number, every: number, volume: number): () => void {
  const sound = new AudioContext();
  const gain = new GainNode(sound, { gain: 0 });
  gain.connect(sound.destination);
  for (const frequency of frequencies) {
    const tone = new OscillatorNode(sound, { frequency });
    tone.connect(gain);
    tone.start();
  }
  const play = () => {
    for (const start of starts) {
      gain.gain.setValueAtTime(volume, sound.currentTime + start);
      gain.gain.setValueAtTime(0, sound.currentTime + start + length);
    }
  };
  play();
  const again = setInterval(play, every * 1000);
  return () => {
    clearInterval(again);
    void sound.close();
  };
}
