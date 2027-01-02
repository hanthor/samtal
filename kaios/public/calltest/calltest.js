// Answers, on the phone itself, whether it can make calls: microphone, camera, WebRTC, the frame transform that call
// encryption needs, and the earpiece. Stands alone, without the rest of the app. Sends nothing anywhere.
"use strict";

const log = document.getElementById("log");
const label = (side, text) => (document.getElementById(`sk-${side}`).textContent = text);
const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const limit = (promise, ms = 15000) =>
  Promise.race([promise, wait(ms).then(() => Promise.reject(new Error(`no answer in ${ms / 1000} s`)))]);
const results = [];
let question;
let running = false;

function line(text, kind = "") {
  const p = document.createElement("p");
  p.textContent = text;
  p.className = kind;
  log.append(p);
  p.scrollIntoView({ block: "end" });
  return p;
}
function result(name, ok, detail = "") {
  results.push(`${name}: ${ok ? "yes" : "NO"}`);
  line(`${name}${detail ? `: ${detail}` : ""}`, ok ? "yes" : "no");
}
const why = (error) => `${error.name || "Error"}: ${error.message || error}`;

/** Waits for the person to press one of the digits. */
function ask(text) {
  line(text, "ask");
  return new Promise((resolve) => (question = resolve));
}
const where = async (what) => {
  const key = await ask(`${what} Where did you hear it? 1 = earpiece, 2 = loudspeaker, 3 = nothing, 0 = again`);
  return { 1: "earpiece", 2: "loudspeaker", 3: "nothing", 0: "again" }[key];
};

const channelContext = (channel) => new AudioContext({ audioChannel: channel });

async function tone(channel) {
  const context = channelContext(channel);
  try {
    await limit(context.resume(), 4000);
    const oscillator = context.createOscillator();
    const gain = context.createGain();
    gain.gain.value = 0.4;
    oscillator.frequency.value = 660;
    oscillator.connect(gain).connect(context.destination);
    oscillator.start();
    await wait(2000);
    oscillator.stop();
  } finally {
    await context.close();
  }
}

/** Two connections in this page, the microphone through them, with the frame transform where there is one. */
async function loopback(stream) {
  const a = new RTCPeerConnection();
  const b = new RTCPeerConnection();
  const frames = { out: 0, in: 0 };
  const workers = [];
  const transform = (end, side) => {
    const worker = new Worker("./transform.js");
    worker.onmessage = ({ data }) => (frames[data.side] = data.frames);
    workers.push(worker);
    end.transform = new RTCRtpScriptTransform(worker, { side });
  };
  a.onicecandidate = (event) => event.candidate && b.addIceCandidate(event.candidate);
  b.onicecandidate = (event) => event.candidate && a.addIceCandidate(event.candidate);
  const arrived = new Promise((resolve) => {
    b.ontrack = (event) => {
      if (window.RTCRtpScriptTransform) transform(event.receiver, "in");
      resolve(event.track);
    };
  });
  const sender = a.addTrack(stream.getAudioTracks()[0], stream);
  if (window.RTCRtpScriptTransform) transform(sender, "out");
  await a.setLocalDescription(await a.createOffer());
  await b.setRemoteDescription(a.localDescription);
  await b.setLocalDescription(await b.createAnswer());
  await a.setRemoteDescription(b.localDescription);
  const track = await limit(arrived);
  return {
    track,
    frames,
    connection: a,
    close: () => (a.close(), b.close(), workers.forEach((worker) => worker.terminate())),
  };
}

/** The app's earpiece path: the received track, through the worklets, into a telephony context. */
async function throughEarpiece(track, millis) {
  const capture = channelContext("normal");
  const play = channelContext("telephony");
  try {
    const url = "../call-worklet.js";
    await limit(Promise.all([capture.audioWorklet.addModule(url), play.audioWorklet.addModule(url)]), 8000);
    const tap = new AudioWorkletNode(capture, "samtal-tap", { numberOfOutputs: 1, outputChannelCount: [1] });
    const sink = new AudioWorkletNode(play, "samtal-play", {
      numberOfInputs: 0,
      outputChannelCount: [1],
      processorOptions: { from: capture.sampleRate },
    });
    const wire = new MessageChannel();
    tap.port.postMessage({ port: wire.port1 }, [wire.port1]);
    sink.port.postMessage({ port: wire.port2 }, [wire.port2]);
    let level = 0;
    sink.port.onmessage = (event) => (level = Math.max(level, event.data.level));
    tap.connect(capture.destination);
    sink.connect(play.destination);
    await limit(Promise.all([capture.resume(), play.resume()]), 4000);
    capture.createMediaStreamSource(new MediaStream([track])).connect(tap);
    await wait(millis);
    return { level, rates: `${capture.sampleRate}/${play.sampleRate} Hz` };
  } finally {
    await Promise.all([capture.close(), play.close()]);
  }
}

async function run() {
  if (running) return;
  running = true;
  label("ok", "");
  log.replaceChildren();
  results.length = 0;

  line(navigator.userAgent);
  result("Secure page", window.isSecureContext);
  line(navigator.b2g ? "KaiOS APIs: present" : "KaiOS APIs: none");

  let stream;
  try {
    line("Asking for the microphone…");
    stream = await limit(navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true } }), 30000);
    result("getUserMedia microphone", true, stream.getAudioTracks()[0].label);
  } catch (error) {
    result("getUserMedia microphone", false, why(error));
  }
  try {
    const video = await limit(navigator.mediaDevices.getUserMedia({ video: { facingMode: "user", width: 320, height: 240 } }), 30000);
    const settings = video.getVideoTracks()[0].getSettings();
    result("getUserMedia camera", true, `${settings.width}x${settings.height}`);
    video.getTracks().forEach((track) => track.stop());
  } catch (error) {
    result("getUserMedia camera", false, why(error));
  }

  result("RTCPeerConnection", !!window.RTCPeerConnection);
  result("RTCRtpScriptTransform", !!window.RTCRtpScriptTransform);
  line(`createEncodedStreams: ${window.RTCRtpSender && "createEncodedStreams" in RTCRtpSender.prototype ? "yes" : "no"}`);
  try {
    const material = await crypto.subtle.importKey("raw", new Uint8Array(16), "HKDF", false, ["deriveKey"]);
    await crypto.subtle.deriveKey(
      { name: "HKDF", hash: "SHA-256", salt: new Uint8Array(8), info: new Uint8Array(8) },
      material, { name: "AES-GCM", length: 128 }, false, ["encrypt"]);
    result("Key derivation", true);
  } catch (error) {
    result("Key derivation", false, why(error));
  }

  let pair;
  if (stream && window.RTCPeerConnection) {
    try {
      pair = await loopback(stream);
      await wait(3000);
      let received = 0;
      for (const report of (await pair.connection.getStats()).values()) {
        if (report.type === "outbound-rtp") received = report.packetsSent;
      }
      result("WebRTC loopback", received > 0, `${pair.connection.connectionState}, ${received} packets`);
      if (window.RTCRtpScriptTransform) {
        result("Frame transform", pair.frames.out > 0 && pair.frames.in > 0, `${pair.frames.out} out, ${pair.frames.in} in`);
      }
    } catch (error) {
      result("WebRTC loopback", false, why(error));
    }
  }

  let heard;
  do {
    line("Playing a tone on the earpiece channel. Hold the phone to your ear.");
    try {
      await tone("telephony");
    } catch (error) {
      line(why(error), "no");
    }
    heard = await where("Telephony tone.");
  } while (heard === "again");
  result("Telephony tone in the earpiece", heard === "earpiece", heard);

  do {
    line("Playing a tone on the media channel.");
    try {
      await tone("content");
    } catch (error) {
      line(why(error), "no");
    }
    heard = await where("Media tone.");
  } while (heard === "again");
  result("Media tone on the loudspeaker", heard === "loudspeaker", heard);

  if (pair) {
    do {
      line("Talk now, for 8 seconds: your own voice should come back in the earpiece, a moment late.");
      try {
        const { level, rates } = await throughEarpiece(pair.track, 8000);
        line(`Loudest ${level.toFixed(3)}, ${rates}`);
      } catch (error) {
        line(why(error), "no");
      }
      heard = await where("Your voice.");
    } while (heard === "again");
    result("Call sound in the earpiece", heard === "earpiece", heard);
    pair.close();
  }
  stream?.getTracks().forEach((track) => track.stop());

  do {
    line("Playing a tone on the ringer channel.");
    try {
      await tone("ringer");
    } catch (error) {
      line(why(error), "no");
    }
    heard = await where("Ringer tone.");
  } while (heard === "again");
  result("Ringer tone heard", heard !== "nothing", heard);

  line("Summary (photograph this):", "ask");
  for (const one of results) line(one);
  label("ok", "Again");
  running = false;
}

document.addEventListener("keydown", (event) => {
  const { key } = event;
  if (question && ["0", "1", "2", "3"].includes(key)) {
    const answer = question;
    question = undefined;
    answer(key);
  } else if (key === "Enter" || key === "MicrophoneToggle") {
    void run();
  } else if (key === "ArrowUp" || key === "ArrowDown") {
    log.scrollTop += key === "ArrowUp" ? -80 : 80;
  } else if (["SoftLeft", "F1", "GoBack", "Backspace", "Escape"].includes(key)) {
    if (location.pathname.endsWith("/calltest/index.html") && history.length > 1) history.back();
    else window.close();
  } else return;
  event.preventDefault();
});
document.getElementById("sk-ok").onclick = () => void run();
line("Checks what calls need on this phone. Press OK to start. Allow the microphone and camera if asked.");
