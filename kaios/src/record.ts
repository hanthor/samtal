// Recording a voice message, and listening to it before it goes. It is sent through the outbox.

import { type Attaching, refused } from "./attach.ts";
import { featuresOf } from "./actions.ts";
import { audioContext, stayAwake } from "./call-audio.ts";
import { encrypted, nameOf } from "./chats.ts";
import { clock } from "./media.ts";
import { featureKind, waveform } from "./outgoing.ts";
import { el, hint, isShowing, type Screen, show } from "./ui.ts";

/** What the phone may be able to record, best first: Ogg Opus is what Samtal for Android sends. */
const TYPES = ["audio/ogg;codecs=opus", "audio/ogg", "audio/webm;codecs=opus", "audio/webm", "audio/mp4"];
const LONGEST_MILLIS = 5 * 60 * 1000;
const SHORTEST_MILLIS = 700;
const EVERY_MILLIS = 100;

const recordingType = () => ("MediaRecorder" in window ? TYPES.find((type) => MediaRecorder.isTypeSupported(type)) : undefined);

export async function record(to: Attaching): Promise<void> {
  const { client, room, queue, flush, back } = to;
  const type = recordingType();
  const mimetype = type?.split(";")[0] ?? "";
  const status = el("p", { className: "note" }, "Starting the microphone…");
  const level = el("meter", { className: "level", min: 0, max: 1, value: 0 });
  /** Lets go of the microphone and what listens to it. */
  let release = () => {};
  let listening: HTMLAudioElement | undefined;
  let url: string | undefined;
  const screen: Screen = {
    title: "Voice message",
    back,
    left: { label: "Cancel", run: back },
    leave: () => {
      release();
      listening?.pause();
      if (url) URL.revokeObjectURL(url);
    },
    render: (root) => root.append(status),
  };
  show(screen);
  const failed = (why: string) => {
    release();
    status.textContent = why;
    status.className = "note error";
    screen.ok = screen.right = undefined;
    screen.render = (root) => root.append(status);
    show(screen);
  };

  const why = !type ? "This phone can't record sound here." : refused(room, "voice", mimetype);
  if (why) return failed(why);
  let stream: MediaStream;
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true } });
  } catch {
    return failed("The microphone can't be used.");
  }
  const letGo = () => stream.getTracks().forEach((track) => track.stop());
  if (!isShowing(screen)) return letGo();

  let recorder: MediaRecorder;
  try {
    recorder = new MediaRecorder(stream, { mimeType: type, audioBitsPerSecond: 32_000 });
  } catch {
    letGo();
    return failed("This phone can't record sound here.");
  }
  const chunks: Blob[] = [];
  const stopped = new Promise<void>((resolve) => (recorder.onstop = () => resolve()));
  recorder.ondataavailable = (event) => chunks.push(event.data);
  recorder.onerror = () => failed("The recording failed.");

  // The loudness is noted as it goes: reading it back from the file would take a weak processor too long.
  let context: AudioContext | undefined;
  let analyser: AnalyserNode | undefined;
  try {
    context = audioContext("normal");
    analyser = context.createAnalyser();
    context.createMediaStreamSource(stream).connect(analyser);
    void context.resume();
  } catch {
    // The message goes without a waveform.
  }
  const samples = new Float32Array(analyser?.fftSize ?? 0);
  const peaks: number[] = [];
  const seconds = featuresOf(room)?.fileLimits(featureKind("voice")).seconds;
  const longest = Math.min(LONGEST_MILLIS, seconds ? seconds * 1000 : Infinity);
  const started = performance.now();
  let duration = 0;
  let ended: Promise<Blob> | undefined;
  const awake = stayAwake();

  const finish = () =>
    (ended ??= (async () => {
      duration = Math.round(Math.min(longest, performance.now() - started));
      release();
      await stopped;
      return new Blob(chunks, { type: mimetype });
    })());

  let sending = false;
  const send = async () => {
    // A second press while the recorder is still stopping must not send it twice.
    if (sending) return;
    sending = true;
    const blob = await finish();
    if (!isShowing(screen)) return;
    if (duration < SHORTEST_MILLIS || !blob.size) return hint("That was too short"), back();
    const bytes = new Uint8Array(await blob.arrayBuffer());
    if (!isShowing(screen)) return;
    screen.ok = undefined;
    const media = { kind: "voice" as const, mimetype, size: bytes.length, duration, waveform: waveform(peaks) };
    queue.add({ roomId: room.roomId, text: `🎤 Voice message ${clock(duration / 1000)}`, encrypted: encrypted(room), media }, bytes).then(
      () => (flush(), back()),
      (error) => failed(`The recording couldn't be kept: ${error instanceof Error ? error.message : error}`),
    );
  };

  /** Stops recording, to listen before sending. */
  const review = async () => {
    if (url || sending) return;
    const blob = await finish();
    if (!isShowing(screen) || duration < SHORTEST_MILLIS) return isShowing(screen) ? void send() : undefined;
    if (url) return;
    url = URL.createObjectURL(blob);
    const audio = (listening = new Audio(url));
    const keys = () => {
      screen.right = { label: audio.paused ? "Play" : "Stop", run: () => void (audio.paused ? audio.play() : audio.pause()) };
      show(screen);
    };
    audio.onplay = audio.onpause = audio.onended = () => isShowing(screen) && keys();
    screen.left = { label: "Delete", run: back };
    status.textContent = `Recorded ${clock(duration / 1000)}`;
    screen.render = (root) => root.append(status);
    keys();
  };

  const tick = setInterval(() => {
    let peak = 0;
    analyser?.getFloatTimeDomainData(samples);
    for (const sample of samples) peak = Math.max(peak, Math.abs(sample));
    peaks.push(peak);
    const passed = performance.now() - started;
    status.textContent = `● Recording ${clock(Math.floor(passed / 1000))}`;
    level.value = Math.sqrt(peak);
    if (passed >= longest) void review();
  }, EVERY_MILLIS);
  // Put away, the phone must not go on listening.
  const hidden = () => document.hidden && void review();
  document.addEventListener("visibilitychange", hidden);
  release = () => {
    release = () => {};
    clearInterval(tick);
    document.removeEventListener("visibilitychange", hidden);
    if (recorder.state !== "inactive") recorder.stop();
    letGo();
    void context?.close();
    awake();
  };

  recorder.start();
  status.textContent = "● Recording 0:00";
  screen.ok = { label: "Send", run: () => void send() };
  screen.right = { label: "Listen", run: () => void review() };
  const who = el("p", { className: "note about" }, `To ${nameOf(client, room)}${encrypted(room) ? "" : " · 🔓 Not encrypted"}`);
  screen.render = (root) => root.append(who, status, level);
  show(screen);
}
