// Carries a call's sound from the audio graph that receives it to the one that plays in the earpiece
// (src/call-audio.ts). "samtal-tap" sends what comes in down a port; "samtal-play" plays what arrives on the other end.
"use strict";

registerProcessor("samtal-tap", class extends AudioWorkletProcessor {
  constructor() {
    super();
    this.port.onmessage = (event) => (this.wire = event.data.port);
  }
  process(inputs) {
    const samples = inputs[0][0];
    if (samples && this.wire) this.wire.postMessage(samples.slice());
    return true;
  }
});

registerProcessor("samtal-play", class extends AudioWorkletProcessor {
  constructor(options) {
    super();
    /** Input samples per output sample: the two graphs may run at different rates. */
    this.step = options.processorOptions.from / sampleRate;
    this.ring = new Float32Array(48000);
    this.written = 0;
    this.read = 0;
    this.primed = false;
    this.peak = 0;
    this.quanta = 0;
    this.port.onmessage = (event) => {
      event.data.port.onmessage = ({ data }) => {
        for (const sample of data) this.ring[this.written++ % this.ring.length] = sample;
        // A queue that only grows would be an ever later voice.
        if (this.written - this.read > this.ring.length / 4) this.read = this.written - 2048;
      };
    };
  }
  process(inputs, outputs) {
    const out = outputs[0][0];
    // About 40 ms in hand before starting, so that one late block isn't a gap.
    if (!this.primed) this.primed = this.written - this.read >= 2048;
    if (this.primed) {
      for (let i = 0; i < out.length; i++) {
        if (this.read + 1 >= this.written) {
          this.primed = false;
          break;
        }
        const at = Math.floor(this.read);
        const part = this.read - at;
        out[i] = this.ring[at % this.ring.length] * (1 - part) + this.ring[(at + 1) % this.ring.length] * part;
        this.peak = Math.max(this.peak, Math.abs(out[i]));
        this.read += this.step;
      }
    }
    if (++this.quanta === 100) {
      this.port.postMessage({ level: this.peak });
      this.peak = this.quanta = 0;
    }
    return true;
  }
});
