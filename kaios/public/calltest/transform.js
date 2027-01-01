// An RTCRtpScriptTransform that flips the bits of every frame on the way out and back again on the way in, and
// counts them: if sound still arrives, frames can be rewritten, which is what call encryption does.
"use strict";
onrtctransform = ({ transformer }) => {
  let frames = 0;
  transformer.readable
    .pipeThrough(new TransformStream({
      transform(frame, controller) {
        const data = new Uint8Array(frame.data);
        for (let i = 0; i < data.length; i++) data[i] ^= 0x5a;
        frame.data = data.buffer;
        controller.enqueue(frame);
        if (++frames % 10 === 0) postMessage({ side: transformer.options.side, frames });
      },
    }))
    .pipeTo(transformer.writable);
};
