"""When is the other one heard? A code of short tones is played into one phone, and recorded where the other is heard.

It is the only measurement that is the same for every app: what an app's own log calls "connected" differs from app to
app, while a sound either comes out of the other phone or it doesn't. The computer's headphones play the code, one cup on
each phone's microphone, so that each phone hears only its own side; the computer's microphone lies between the phones.

The code changes its tone every 40 ms, in an order that never repeats itself. That tells the sound that went through the
call, which comes later, from the headphones' own sound, and says how much later it comes.
"""
import array
import math
import operator
import random
import subprocess
import tempfile
import time
import wave

RATE = 8_000
SLOT = 0.04
HOP = 0.01
SECONDS = 120
TONES = [600 + 280 * number for number in range(8)]
_SAMPLES = round(RATE * SLOT)
_HOP = round(RATE * HOP)
_HOPS_PER_SLOT = round(SLOT / HOP)
# How much later than the headphones a call can be heard, and how far the delay wanders while the call settles.
_LONGEST = round(2.5 / HOP)
_WANDER = round(0.08 / HOP)


def code(seconds=SECONDS):
    """Which tone plays in which slot."""
    order, choice = [], random.Random(4153)
    while len(order) < round(seconds / SLOT):
        order.append(choice.choice([tone for tone in range(len(TONES)) if tone not in order[-2:]]))
    return order


def tones(seconds=SECONDS):
    """The code as samples between -1 and 1."""
    ramp = round(RATE * 0.004)
    samples = []
    for tone in code(seconds):
        step = 2 * math.pi * TONES[tone] / RATE
        for at in range(_SAMPLES):
            samples.append(math.sin(step * at) * min(1, at / ramp, (_SAMPLES - 1 - at) / ramp))
    return samples


def write(path, left, seconds=SECONDS):
    """A stereo file with the code on one side and silence on the other."""
    both = array.array("h")
    for sample in tones(seconds):
        loud = round(sample * 20_000)
        both.extend((loud, 0) if left else (0, loud))
    with wave.open(str(path), "wb") as file:
        file.setnchannels(2)
        file.setsampwidth(2)
        file.setframerate(RATE)
        file.writeframes(both.tobytes())


def _shares(samples):
    """For every 10 ms, how much of the sound is each tone."""
    window = [0.5 - 0.5 * math.cos(2 * math.pi * at / _SAMPLES) for at in range(_SAMPLES)]
    waves = [
        [[turn(2 * math.pi * tone * at / RATE) * window[at] for at in range(_SAMPLES)] for turn in (math.sin, math.cos)]
        for tone in TONES
    ]
    shares = []
    for start in range(0, len(samples) - _SAMPLES + 1, _HOP):
        piece = samples[start:start + _SAMPLES]
        powers = [sum(sum(map(operator.mul, piece, part)) ** 2 for part in parts) for parts in waves]
        total = sum(map(operator.mul, piece, piece)) * _SAMPLES * 0.19 + 1e-9  # What a pure tone would have.
        shares.append([min(1.0, power / total) for power in powers])
    return shares


def _match(shares, order, lag, first, last):
    """How well the recording fits the code played [lag] hops before, in slots [first] to [last]."""
    fits = [
        shares[slot * _HOPS_PER_SLOT + lag][order[slot]]
        for slot in range(first, last)
        if 0 <= slot * _HOPS_PER_SLOT + lag < len(shares)
    ]
    return sum(fits) / len(fits) if len(fits) >= (last - first) / 2 else 0.0


def heard(samples, before=1.0):
    """(when the call was first heard in the recording, how much later than spoken), in seconds; None for silence.

    The code starts as the recording does, give or take half a second. There is no call yet in the first [before] seconds:
    what is heard then comes straight from the headphones.
    """
    order = code()
    shares = _shares(samples)
    slots = min(len(order), len(shares) // _HOPS_PER_SLOT)
    early = round(before / SLOT)
    direct = max(range(0, round(0.5 / HOP)), key=lambda lag: _match(shares, order, lag, 0, early))
    if _match(shares, order, direct, 0, early) < 0.3:
        direct = None  # The headphones keep their sound to themselves.
    late = max(0, slots - round(6 / SLOT))
    lags = [lag for lag in range(0, _LONGEST) if direct is None or lag > direct + 4]
    scores = {lag: _match(shares, order, lag, late, slots) for lag in lags}
    best = max(scores, key=scores.get)
    if scores[best] < max(0.25, 2.5 * sorted(scores.values())[len(scores) // 2]):
        return None
    enough = max(0.2, scores[best] / 2)
    firsts = []
    for lag in range(max(lags[0], best - _WANDER), best + _WANDER + 1):
        fits = [
            shares[slot * _HOPS_PER_SLOT + lag][order[slot]] if slot * _HOPS_PER_SLOT + lag < len(shares) else 0
            for slot in range(slots)
        ]
        # Seven of eight, beginning with three: a tone or two fit by chance, that many don't.
        found = next((
            slot for slot in range(slots - 8)
            if min(fits[slot:slot + 3]) > enough and sum(fit > enough for fit in fits[slot:slot + 8]) >= 7
        ), None)
        if found is not None:
            firsts.append((sum(fits[found:found + 8]), found, lag))
    if not firsts:
        return None
    earliest = min(found for _, found, _ in firsts)
    # Neighbouring delays fit a little too, and seem to begin earlier.
    _, found, lag = max(first for first in firsts if first[1] <= earliest + 4)
    return found * SLOT + lag * HOP, (best - direct) * HOP if direct is not None else None


class Listening:
    """Plays the code on one side of the headphones and records, from now until [finish]."""

    def __init__(self, left):
        self.directory = tempfile.TemporaryDirectory()
        played = f"{self.directory.name}/code.wav"
        write(played, left)
        self.record = subprocess.Popen(
            ["arecord", "-q", "-t", "raw", "-f", "S16_LE", "-c", "1", "-r", str(RATE), f"{self.directory.name}/heard"],
            stderr=subprocess.PIPE)
        self.play = subprocess.Popen(["aplay", "-q", played], stderr=subprocess.PIPE)
        self.asked = time.time()

    def finish(self):
        """(when the call was first heard, in the computer's time; how much later than spoken, in seconds) or None."""
        stopped = time.time()
        for process in (self.record, self.play):
            process.terminate()
            process.wait()
        samples = array.array("h")
        with open(f"{self.directory.name}/heard", "rb") as file:
            data = file.read()
        samples.frombytes(data[:len(data) // 2 * 2])
        self.directory.cleanup()
        # The recording's end is what is known to be now; its beginning depends on how fast the sound card woke up.
        began = max(self.asked, stopped - len(samples) / RATE)
        found = heard([sample / 32_768 for sample in samples])
        return found and (began + found[0], found[1])
