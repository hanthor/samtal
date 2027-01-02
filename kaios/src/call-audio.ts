// Where a call is heard. On KaiOS the earpiece is an audio channel: only an AudioContext made for "telephony" plays
// through it, and only in an app whose manifest is a core one with `audio-channel-telephony`. Such a context is an
// audio graph of its own, which a track from the connection can't be joined to directly, so the sound is carried
// across by two small worklets. The loudspeaker plays in an ordinary <audio> element.

type Channel = "normal" | "content" | "telephony" | "ringer";

/** A context on a KaiOS audio channel; other browsers ignore the channel. */
export function audioContext(channel: Channel): AudioContext {
  return new AudioContext({ audioChannel: channel } as AudioContextOptions);
}

interface B2g {
  audioChannelManager?: { volumeControlChannel: string };
  requestWakeLock?: (topic: string) => { unlock: () => void };
}
const b2g = () => (navigator as unknown as { b2g?: B2g }).b2g;

/** Keeps the phone's processor awake until the returned function is called. */
export function stayAwake(): () => void {
  try {
    const lock = b2g()?.requestWakeLock?.("cpu");
    return () => lock?.unlock();
  } catch {
    return () => {};
  }
}

function volumeKeys(channel: string): void {
  try {
    const manager = b2g()?.audioChannelManager;
    if (manager) manager.volumeControlChannel = channel;
  } catch {
    // The volume keys keep their usual channel.
  }
}

const WORKLET = new URL("call-worklet.js", document.baseURI).href;

/** The others' sound, in the earpiece or aloud. */
export class CallOutput {
  private speaker: boolean;
  private tracks = new Map<MediaStreamTrack, { element: HTMLAudioElement; source?: AudioNode; tap?: AudioWorkletNode }>();
  private graph?: Promise<{ capture: AudioContext; play: AudioContext; mixer: AudioNode }>;
  /** How loud what reaches the earpiece is, 0 to 1. */
  level = 0;
  /** Why the earpiece can't be used, if it can't. */
  problem = "";

  constructor(speaker: boolean) {
    this.speaker = speaker;
    volumeKeys(speaker ? "content" : "telephony");
  }

  get onSpeaker(): boolean {
    return this.speaker;
  }

  private earpiece() {
    this.graph ??= (async () => {
      const capture = audioContext("normal");
      const play = audioContext("telephony");
      await Promise.all([capture.audioWorklet.addModule(WORKLET), play.audioWorklet.addModule(WORKLET)]);
      const tap = new AudioWorkletNode(capture, "samtal-tap", { numberOfOutputs: 1, outputChannelCount: [1] });
      const sink = new AudioWorkletNode(play, "samtal-play", {
        numberOfInputs: 0,
        outputChannelCount: [1],
        processorOptions: { from: capture.sampleRate },
      });
      // The two audio threads talk to each other, so a busy page doesn't break the sound.
      const wire = new MessageChannel();
      tap.port.postMessage({ port: wire.port1 }, [wire.port1]);
      sink.port.postMessage({ port: wire.port2 }, [wire.port2]);
      sink.port.onmessage = (event) => (this.level = event.data.level);
      // A node runs while it leads somewhere; this one only ever puts out silence.
      tap.connect(capture.destination);
      sink.connect(play.destination);
      // Without a sound device a context never starts, and resume() never settles.
      const started = Promise.all([capture.resume(), play.resume()]).then(() => true);
      if (!(await Promise.race([started, new Promise<boolean>((done) => setTimeout(done, 3000, false))]))) {
        void capture.close();
        void play.close();
        throw new Error("the sound didn't start");
      }
      return { capture, play, mixer: tap };
    })();
    return this.graph;
  }

  async add(track: MediaStreamTrack): Promise<void> {
    if (this.tracks.has(track)) return;
    const element = new Audio();
    element.srcObject = new MediaStream([track]);
    element.muted = !this.speaker;
    this.tracks.set(track, { element });
    element.play().catch(() => {});
    await this.route(track);
  }

  private async route(track: MediaStreamTrack): Promise<void> {
    const entry = this.tracks.get(track);
    if (!entry) return;
    entry.source?.disconnect();
    entry.source = undefined;
    entry.element.muted = !this.speaker;
    if (this.speaker) return;
    try {
      const { capture, mixer } = await this.earpiece();
      // Switched to the speaker, or gone, while the worklets loaded.
      if (this.speaker || this.tracks.get(track) !== entry || entry.source) return;
      entry.source = capture.createMediaStreamSource(new MediaStream([track]));
      entry.source.connect(mixer);
    } catch (error) {
      // Better aloud than not at all.
      this.problem = `No earpiece: ${error instanceof Error ? error.message : error}`;
      entry.element.muted = false;
    }
  }

  remove(track: MediaStreamTrack): void {
    const entry = this.tracks.get(track);
    if (!entry) return;
    entry.source?.disconnect();
    entry.element.srcObject = null;
    this.tracks.delete(track);
  }

  async setSpeaker(on: boolean): Promise<void> {
    this.speaker = on;
    this.level = 0;
    volumeKeys(on ? "content" : "telephony");
    await Promise.all([...this.tracks.keys()].map((track) => this.route(track)));
  }

  close(): void {
    for (const track of [...this.tracks.keys()]) this.remove(track);
    this.graph?.then(({ capture, play }) => (void capture.close(), void play.close())).catch(() => {});
    this.graph = undefined;
    volumeKeys("notification");
  }
}

/** A ringtone, or the tone the caller hears, until the returned function is called. */
export function ringing(kind: "incoming" | "outgoing"): () => void {
  let context: AudioContext | undefined;
  let timer: number | undefined;
  try {
    context = audioContext(kind === "incoming" ? "ringer" : "telephony");
    const beep = () => {
      const tone = context!.createOscillator();
      const gain = context!.createGain();
      gain.gain.value = kind === "incoming" ? 0.5 : 0.15;
      tone.frequency.value = kind === "incoming" ? 880 : 425;
      tone.connect(gain).connect(context!.destination);
      tone.start();
      tone.stop(context!.currentTime + 1);
      if (kind === "incoming") navigator.vibrate?.([600, 200, 600]);
    };
    beep();
    timer = window.setInterval(beep, kind === "incoming" ? 2500 : 4000);
    void context.resume();
  } catch {
    // Silent, the screen still says so.
  }
  return () => {
    clearInterval(timer);
    navigator.vibrate?.(0);
    void context?.close();
    context = undefined;
  };
}
