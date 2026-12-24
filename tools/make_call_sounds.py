#!/usr/bin/env python3
"""Writes Samtal's call sounds into app/src/main/res/raw. They are synthesised here, so they are the project's own.

The element_call_* names replace the sounds of the same name in the Element Call library. Its ringback is replaced by
silence: Samtal plays the ringback itself (send_ringback, or the clip the person called has chosen).
"""
import math, pathlib, struct, wave

RATE = 22050
OUT = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res/raw"


def note(freq, ms, gain=0.28, decay=4.0):
    """A soft bell: a sine and a quiet octave, quick to start, fading out."""
    n = RATE * ms // 1000
    out = []
    for i in range(n):
        t = i / RATE
        envelope = min(1.0, t / 0.008) * math.exp(-decay * i / n) * min(1.0, (n - i) / (RATE * 0.01))
        value = math.sin(2 * math.pi * freq * t) + 0.18 * math.sin(4 * math.pi * freq * t)
        out.append(value / 1.18 * envelope * gain)
    return out


def rest(ms):
    return [0.0] * (RATE * ms // 1000)


def save(name, samples):
    OUT.mkdir(parents=True, exist_ok=True)
    with wave.open(str(OUT / f"{name}.wav"), "wb") as f:
        f.setnchannels(1)
        f.setsampwidth(2)
        f.setframerate(RATE)
        f.writeframes(b"".join(struct.pack("<h", int(s * 32767)) for s in samples))


C5, E5, G5, A4 = 523.25, 659.25, 783.99, 440.0
phrase = note(A4, 180, 0.22, 2.5) + note(E5, 420, 0.22, 3.5)
save("send_ringback", phrase + rest(120) + phrase + rest(1900))
save("send_connecting", note(E5, 140, 0.16))
save("element_call_join_call", note(C5, 110) + note(G5, 260))
save("element_call_left_call", note(G5, 110) + note(C5, 260))
save("element_call_call_declined", (note(A4, 200, 0.25, 1.5) + rest(150)) * 3)
save("element_call_call_timeout", note(E5, 160) + note(C5, 160) + note(A4, 360))
save("element_call_ringtone", rest(500))
