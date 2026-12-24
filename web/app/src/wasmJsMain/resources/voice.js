// Voice messages: recording and playing them.

// The phone app's own kind first, then what most apps can play. Safari has MP4 alone.
const KINDS = [['audio/ogg;codecs=opus', 'ogg'], ['audio/mp4;codecs=mp4a.40.2', 'm4a'], ['audio/mp4', 'm4a'], ['audio/webm;codecs=opus', 'webm']];
const kind = () => KINDS.find(([mime]) => MediaRecorder.isTypeSupported(mime));

export const possible = () => 'MediaRecorder' in globalThis && !!navigator.mediaDevices && !!kind();

/** Starts recording; fails when the person or the browser won't have it. */
export async function record() {
    const microphone = await navigator.mediaDevices.getUserMedia({ audio: true });
    const sound = new AudioContext();
    const end = () => { microphone.getTracks().forEach(track => track.stop()); sound.close(); };
    try {
        const meter = new AnalyserNode(sound, { fftSize: 2048 });
        new MediaStreamAudioSourceNode(sound, { mediaStream: microphone }).connect(meter);
        const samples = new Float32Array(meter.fftSize);
        const [mimeType, ending] = kind();
        const recorder = new MediaRecorder(microphone, { mimeType, audioBitsPerSecond: 32_000 });
        const parts = [];
        recorder.ondataavailable = event => parts.push(event.data);
        recorder.start();
        const started = performance.now();
        return {
            /** How loud it is, from 0 to 1. */
            level() {
                meter.getFloatTimeDomainData(samples);
                return samples.reduce((most, sample) => Math.max(most, Math.abs(sample)), 0);
            },
            millis: () => performance.now() - started,
            async stop() {
                const millis = performance.now() - started;
                if (recorder.state !== 'inactive') await new Promise(resolve => { recorder.onstop = resolve; recorder.stop(); });
                end();
                const mime = mimeType.split(';')[0];
                return { name: `voice.${ending}`, mime, millis, bytes: new Uint8Array(await new Blob(parts, { type: mime }).arrayBuffer()) };
            },
            cancel() {
                if (recorder.state !== 'inactive') recorder.stop();
                end();
            },
        };
    } catch (failure) {
        end();
        throw failure;
    }
}

/** Plays a recording; fails when the browser can't. */
export async function play(data, mime, ended) {
    const address = URL.createObjectURL(new Blob([data], { type: mime ?? '' }));
    const audio = new Audio(address);
    const stop = () => { audio.pause(); URL.revokeObjectURL(address); };
    audio.onended = () => { stop(); ended(); };
    try {
        await audio.play();
    } catch (failure) {
        stop();
        throw failure;
    }
    return { millis: () => audio.currentTime * 1000, pause: () => audio.pause(), resume: () => { audio.play(); }, stop };
}
