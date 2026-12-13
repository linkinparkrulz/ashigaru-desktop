#!/usr/bin/env python3
"""Original background music for the promotional videos, synthesized here so it carries no licence: warm pads, a plucked arpeggio,
a round bass and a light half-time beat, laid out to the length of the video it goes under.

    python3 docs/promo/music.py swaps|overview|mix <seconds> <out.wav>

Each video has its own key, tempo and chords. The track opens on the pads alone (under the title card), brings in bass and
arpeggio, then the beat, and drops back to pads and arpeggio for the end card. Needs numpy only.
"""
import sys
import wave

import numpy as np

SR = 44100

#Chord shapes as intervals from the root
MIN9 = [3, 7, 10, 14]       # rootless minor ninth
MAJ7 = [0, 4, 7, 11]
ADD9 = [0, 4, 7, 14]
SIX = [0, 4, 7, 9]
MIN7 = [0, 3, 7, 10]
SUS2 = [0, 2, 7, 12]

#Per video: tempo, and the progression as (root pitch class, shape), two bars a chord
STYLES = {
    "swaps": {"bpm": 100, "chords": [(2, MIN9), (10, MAJ7), (5, ADD9), (0, SIX)], "seed": 7},
    "overview": {"bpm": 88, "chords": [(9, MIN7), (5, MAJ7), (0, ADD9), (7, SUS2)], "seed": 11},
    "mix": {"bpm": 84, "chords": [(4, MIN9), (0, MAJ7), (7, SIX), (2, SUS2)], "seed": 23},
}


def hz(midi):
    return 440.0 * 2 ** ((midi - 69) / 12)


def voice(root, shape, low, high):
    """The chord's notes, each put in the octave that keeps it between low and high (a close voicing that moves little)"""
    notes = []
    for interval in shape:
        pc = (root + interval) % 12
        n = low + ((pc - low) % 12)
        while n >= high:
            n -= 12
        notes.append(n)
    return sorted(notes)


def envelope(n, attack, release, total):
    """Attack, hold, release over n samples, in seconds"""
    t = np.arange(n) / SR
    env = np.minimum(1.0, t / max(attack, 1e-4))
    tail = total - release
    env *= np.where(t > tail, np.clip(1 - (t - tail) / release, 0, 1), 1.0)
    return env


def add(buf, start, sig, gain=1.0, pan=0.0):
    """Mixes a mono signal into a stereo buffer at a sample offset, panned -1 (left) to 1 (right)"""
    if start >= buf.shape[1]:
        return
    end = min(buf.shape[1], start + len(sig))
    left, right = np.cos((pan + 1) * np.pi / 4), np.sin((pan + 1) * np.pi / 4)
    buf[0, start:end] += sig[:end - start] * gain * left
    buf[1, start:end] += sig[:end - start] * gain * right


def pad_note(freq, seconds, rng):
    """A soft, slightly detuned stack of harmonics, like a filtered saw ensemble"""
    n = int(seconds * SR)
    t = np.arange(n) / SR
    out = np.zeros(n)
    for detune in (-0.006, 0.0, 0.0055):
        f = freq * (1 + detune)
        phase = rng.uniform(0, 2 * np.pi)
        for h in range(1, 17):
            if f * h > 11000:
                break
            out += np.sin(2 * np.pi * f * h * t + phase * h) / h ** 1.15
    #A slow swell, so the chord breathes
    out *= 1 + 0.12 * np.sin(2 * np.pi * 0.18 * t + rng.uniform(0, 6))
    return out / 3


def pluck(freq, seconds):
    n = int(seconds * SR)
    t = np.arange(n) / SR
    #Bright at the pick, mellowing as it rings: each harmonic dies away faster than the one below it
    tone = np.zeros(n)
    for h in range(1, 9):
        if freq * h > 12000:
            break
        tone += np.sin(2 * np.pi * freq * h * t) * np.exp(-t * (4 + 6 * h)) / h ** 0.8
    return tone * np.exp(-t * 4.5) * np.minimum(1, t / 0.003)


def bass_note(freq, seconds):
    n = int(seconds * SR)
    t = np.arange(n) / SR
    tone = np.sin(2 * np.pi * freq * t) + 0.3 * np.sin(2 * np.pi * 2 * freq * t) * np.exp(-t * 4)
    tone = np.tanh(1.6 * tone) / np.tanh(1.6)
    return tone * np.exp(-t * 2.2) * np.minimum(1, t / 0.01) * envelope(n, 0.005, 0.06, seconds)


def highpass_noise(seconds, cutoff, rng):
    n = int(seconds * SR)
    spectrum = np.fft.rfft(rng.standard_normal(n))
    freqs = np.fft.rfftfreq(n, 1 / SR)
    spectrum *= 1 / (1 + (cutoff / np.maximum(freqs, 1)) ** 4)
    return np.fft.irfft(spectrum, n)


def kick():
    t = np.arange(int(0.45 * SR)) / SR
    freq = 46 + 84 * np.exp(-t * 32)
    phase = 2 * np.pi * np.cumsum(freq) / SR
    return np.sin(phase) * np.exp(-t * 7.5) * np.minimum(1, t / 0.002)


def snare(rng):
    t = np.arange(int(0.3 * SR)) / SR
    noise = highpass_noise(0.3, 900, rng)
    noise /= np.abs(noise).max()
    return (noise * np.exp(-t * 16) + 0.35 * np.sin(2 * np.pi * 185 * t) * np.exp(-t * 28)) * np.minimum(1, t / 0.001)


def hat(rng):
    t = np.arange(int(0.08 * SR)) / SR
    noise = highpass_noise(0.08, 7500, rng)
    noise /= np.abs(noise).max()
    return noise * np.exp(-t * 70)


def reverb(x, seconds, rng):
    """A plain hall: convolution with decaying noise, a little darker for the left and right to differ"""
    n = int(seconds * SR)
    t = np.arange(n) / SR
    out = np.zeros_like(x)
    size = 1 << int(np.ceil(np.log2(x.shape[1] + n)))
    for ch in range(2):
        ir = rng.standard_normal(n) * np.exp(-t * 3.2 / seconds * 2.3)
        ir[:int(0.018 * SR)] = 0
        spectrum = np.fft.rfft(ir, size)
        freqs = np.fft.rfftfreq(size, 1 / SR)
        spectrum *= 1 / (1 + (freqs / 7000) ** 2)
        wet = np.fft.irfft(np.fft.rfft(x[ch], size) * spectrum, size)[:x.shape[1]]
        out[ch] = wet / np.sqrt(np.sum(ir ** 2))
    return out


def tilt(x):
    """A little more air and a little less boom across the whole mix: a smooth shelf up above 2.5 kHz, down below 120 Hz"""
    size = x.shape[1]
    freqs = np.fft.rfftfreq(size, 1 / SR)
    gain_db = 5.0 / (1 + (2500 / np.maximum(freqs, 1)) ** 2) - 2.5 / (1 + (np.maximum(freqs, 1) / 120) ** 2)
    gain = 10 ** (gain_db / 20)
    return np.stack([np.fft.irfft(np.fft.rfft(ch) * gain, size) for ch in x])


def compose(style, seconds):
    rng = np.random.default_rng(style["seed"])
    beat = 60 / style["bpm"]
    bar = 4 * beat
    bars = int(np.ceil(seconds / bar)) + 1
    n = int((bars * bar + 4) * SR)
    pads, arps, bass, drums = (np.zeros((2, n)) for _ in range(4))
    kicks = []

    intro, beat_in, outro = 2, 4, max(5, bars - 3)
    chords = style["chords"]
    for b in range(bars):
        root, shape = chords[(b // 2) % len(chords)]
        at = int(b * bar * SR)
        notes = voice(root, shape, 52, 67)
        #Pads: a chord every two bars, overlapping into the next
        if b % 2 == 0:
            length = 2 * bar + 1.6
            for i, note in enumerate(notes):
                sig = pad_note(hz(note), length, rng) * envelope(int(length * SR), 1.4, 1.6, length)
                add(pads, at, sig, 0.085, pan=(-0.45, -0.15, 0.15, 0.45)[i % 4])
        #Bass from the third bar to the last but one
        if intro <= b < bars - 1:
            low = 36 + ((root - 36) % 12)
            for step, length, interval, vel in ((0, 1.5, 0, 1.0), (3, 0.5, 0, 0.7), (6, 1.0, 7, 0.8)):
                add(bass, at + int(step * beat / 2 * SR), bass_note(hz(low + interval), length * beat + 0.1), 0.17 * vel)
        #Arpeggio, eighths, up and down the chord an octave above, from the third bar
        if b >= intro:
            tones = [x + 12 for x in notes]
            order = [0, 1, 2, 3, 2, 1, 3, 2] if b % 2 == 0 else [0, 2, 1, 3, 1, 2, 3, 1]
            for step, idx in enumerate(order):
                start = at + int((step * beat / 2 + (0.02 if step % 2 else 0)) * SR)
                vel = 0.75 + 0.25 * rng.random()
                pan = -0.35 if step % 2 == 0 else 0.35
                add(arps, start, pluck(hz(tones[idx]), 0.9), 0.085 * vel, pan)
                #Echo of the note three sixteenths later, on the other side
                add(arps, start + int(0.75 * beat * SR), pluck(hz(tones[idx]), 0.9), 0.035 * vel, -pan)
        #Beat: half time, from the fifth bar until the outro
        if beat_in <= b < outro:
            for step in range(8):
                start = at + int((step * beat / 2 + (0.03 if step % 2 else 0)) * SR)
                add(drums, start, hat(rng), 0.09 if step % 2 else 0.14, pan=0.2)
            add(drums, at, kick(), 0.42)
            kicks.append(at)
            add(drums, at + int(2 * beat * SR), snare(rng), 0.13, pan=-0.05)
            if b % 2 == 1:
                add(drums, at + int(3.5 * beat * SR), kick(), 0.27)
                kicks.append(at + int(3.5 * beat * SR))

    #The pads give way a little to each kick, so the beat breathes
    duck = np.ones(n)
    shape = 1 - 0.28 * np.exp(-np.arange(int(0.5 * SR)) / SR * 7)
    for k in kicks:
        end = min(n, k + len(shape))
        duck[k:end] = np.minimum(duck[k:end], shape[:end - k])
    pads *= duck

    wet = reverb(pads * 0.6 + arps, 2.6, rng)
    mix = pads + arps * 0.9 + bass + drums + 0.55 * wet
    mix = mix[:, :int(seconds * SR)]
    mix = tilt(mix)
    #Gentle glue, then fades: in over the title card, out under the end card
    mix = np.tanh(mix * 1.4) / 1.4
    fade_in, fade_out = int(1.5 * SR), int(3.5 * SR)
    mix[:, :fade_in] *= np.linspace(0, 1, fade_in)
    mix[:, -fade_out:] *= np.linspace(1, 0, fade_out) ** 1.5
    return mix / np.abs(mix).max() * 0.89


def write_wav(path, stereo):
    pcm = (np.clip(stereo.T, -1, 1) * 32767).astype("<i2")
    with wave.open(str(path), "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())


def make(video, seconds, out):
    write_wav(out, compose(STYLES[video], seconds))


if __name__ == "__main__":
    make(sys.argv[1], float(sys.argv[2]), sys.argv[3])
