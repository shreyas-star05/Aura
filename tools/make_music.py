"""Synthesise Aura's soothing music loops and chimes (original sounds, no samples).

    python3 tools/make_music.py

Writes app/src/main/assets/audio/music/<key>.ogg (seamless 96 s loops) and audio/sfx/*.m4a
"""
import os
import subprocess
import tempfile

import numpy as np
import soundfile as sf
from scipy.signal import butter, fftconvolve, sosfilt

SR = 44100
L = 96.0  # loop length, a whole number of chord cycles
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MUSIC = os.path.join(ROOT, "app/src/main/assets/audio/music")
SFX = os.path.join(ROOT, "app/src/main/assets/audio/sfx")


def midi(n):
    return 440.0 * 2 ** ((n - 69) / 12)


def lp(x, hz, order=2):
    return sosfilt(butter(order, hz, "low", fs=SR, output="sos"), x)


def bp(x, lo, hi, order=2):
    return sosfilt(butter(order, [lo, hi], "band", fs=SR, output="sos"), x)


def ir(seconds=3.0, decay=0.9, seed=0):
    r = np.random.default_rng(seed)
    n = int(seconds * SR)
    t = np.arange(n) / SR
    x = lp(r.standard_normal(n) * np.exp(-t / decay), 4200)
    return x / np.sqrt(np.sum(x ** 2))


IRL, IRR = ir(seed=1), ir(seed=2)


def verb(mono, wet=0.5, dry=0.8):
    n = len(mono)
    return np.stack([dry * mono + wet * fftconvolve(mono, IRL)[:n], dry * mono + wet * fftconvolve(mono, IRR)[:n]], 1)


def loopify(st, extra):
    """Crossfade the tail (extra seconds past L) into the head so the loop has no seam."""
    n, e = int(L * SR), int(extra * SR)
    out = st[:n].copy()
    fade = np.linspace(0, 1, e)[:, None]
    out[:e] = out[:e] * fade + st[n:n + e] * (1 - fade)
    return out


def norm(st, rms_db=-21.0, peak=0.7):
    rms = np.sqrt(np.mean(st ** 2)) + 1e-9
    st = st * (10 ** (rms_db / 20) / rms)
    p = np.abs(st).max()
    return st * (peak / p) if p > peak else st


def write_ogg(name, st):
    os.makedirs(MUSIC, exist_ok=True)
    with tempfile.NamedTemporaryFile(suffix=".wav") as tmp:
        sf.write(tmp.name, st.astype(np.float32), SR)
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", tmp.name, "-c:a", "libvorbis", "-q:a", "3",
                        os.path.join(MUSIC, f"{name}.ogg")], check=True)


def write_m4a(name, st):
    os.makedirs(SFX, exist_ok=True)
    with tempfile.NamedTemporaryFile(suffix=".wav") as tmp:
        sf.write(tmp.name, st.astype(np.float32), SR)
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", tmp.name, "-c:a", "aac", "-b:a", "128k",
                        os.path.join(SFX, f"{name}.m4a")], check=True)


EXTRA = 6.0
N = int((L + EXTRA) * SR)
T = np.arange(N) / SR
RNG = np.random.default_rng(42)

CHORDS = [[48, 55, 60, 64, 71], [45, 52, 57, 60, 67], [41, 48, 53, 57, 64], [43, 50, 55, 57, 62]]


def pad(level=1.0, cutoff=1700, chord_len=6.0, octave=0):
    out = np.zeros(N)
    start, k = 0.0, 0
    while start < L + EXTRA:
        notes = CHORDS[k % 4]
        s, e = int(start * SR), min(N, int((start + chord_len + 3.0) * SR))
        tt = np.arange(e - s) / SR
        env = np.minimum(1, tt / 2.2) * np.clip((chord_len + 3.0 - tt) / 3.0, 0, 1)
        seg = np.zeros(e - s)
        for j, n in enumerate(notes):
            f = midi(n + 12 * octave)
            amp = 0.55 if j == 0 else 0.33
            lfo = 1 + 0.18 * np.sin(2 * np.pi * (0.11 + 0.03 * j) * tt + j)
            for det in (-0.0035, 0.0, 0.0035):
                ph = 2 * np.pi * f * (1 + det) * (tt + start) + RNG.uniform(0, 6.28)
                seg += amp * lfo * (np.sin(ph) + 0.22 * np.sin(2 * ph) + 0.06 * np.sin(3 * ph)) / 3
        out[s:e] += seg * env
        start += chord_len
        k += 1
    return lp(out, cutoff) * level


def bell(f, dur, amp, partials=((1.0, 1.0, 2.6), (2.76, 0.32, 1.4), (5.40, 0.12, 0.8), (8.93, 0.05, 0.45)), beat=0.0):
    tt = np.arange(int(dur * SR)) / SR
    y = np.zeros_like(tt)
    for r, a, d in partials:
        y += a * np.sin(2 * np.pi * f * r * tt) * np.exp(-tt / d)
        if beat:
            y += a * 0.6 * np.sin(2 * np.pi * (f * r + beat * r) * tt) * np.exp(-tt / d)
    return amp * y * np.minimum(1, tt / 0.004)


def place(buf, x, at):
    s = int(at * SR)
    e = min(len(buf), s + len(x))
    if s < len(buf):
        buf[s:e] += x[: e - s]


def dawn():
    return norm(loopify(verb(pad(), wet=0.55, dry=0.75), EXTRA))


def keys():
    base = pad(level=0.35, cutoff=1200)
    notes = np.zeros(N)
    scale = [60, 62, 64, 67, 69, 72, 74, 76, 79]
    t = 0.5
    while t < L + EXTRA - 1:
        n = scale[RNG.integers(0, len(scale))]
        y = bell(midi(n), 4.0, 0.22, partials=((1.0, 1.0, 1.6), (2.0, 0.25, 0.9), (3.0, 0.08, 0.5), (4.2, 0.04, 0.3)))
        place(notes, y, t)
        if RNG.random() < 0.35:
            place(notes, bell(midi(n - 12), 4.0, 0.12, partials=((1.0, 1.0, 2.0), (2.0, 0.2, 1.0))), t + 0.02)
        t += RNG.choice([1.2, 1.6, 2.0, 2.4])
    return norm(loopify(verb(base + lp(notes, 5000), wet=0.6, dry=0.7), EXTRA))


def rain():
    white = RNG.standard_normal(N)
    hiss = bp(white, 500, 7000) * (0.75 + 0.25 * np.sin(2 * np.pi * 0.07 * T))
    drops = np.zeros(N)
    for at in RNG.uniform(0, L + EXTRA, 1400):
        d = bp(RNG.standard_normal(int(0.03 * SR)), 1500, 6000) * np.exp(-np.arange(int(0.03 * SR)) / (0.006 * SR))
        place(drops, d * RNG.uniform(0.05, 0.25), at)
    hum = pad(level=0.35, cutoff=700, octave=-1)
    mono = 0.35 * hiss + drops + hum
    st = verb(mono, wet=0.35, dry=0.9)
    return norm(loopify(st, EXTRA))


def bowls():
    buf = np.zeros(N)
    freqs = [196.0, 220.0, 261.6, 293.7, 329.6]
    t = 0.3
    i = 0
    while t < L + EXTRA - 2:
        f = freqs[(i * 3) % len(freqs)]
        place(buf, bell(f, 11.0, 0.45, partials=((1.0, 1.0, 5.0), (2.71, 0.35, 3.2), (5.2, 0.12, 1.8), (8.6, 0.05, 1.0)), beat=0.9), t)
        t += RNG.choice([7.0, 8.5, 10.0])
        i += 1
    drone = pad(level=0.2, cutoff=600, octave=-1)
    return norm(loopify(verb(buf + drone, wet=0.6, dry=0.7), EXTRA))


def ocean():
    brown = np.cumsum(RNG.standard_normal(N))
    brown = brown - lp(brown, 0.5, 1)
    brown /= np.abs(brown).max() + 1e-9
    swell = np.zeros(N)
    t = 0.0
    while t < L + EXTRA:
        per = RNG.uniform(7.5, 11.0)
        tt = np.arange(int(per * SR)) / SR
        env = np.sin(np.pi * tt / per) ** 3
        place(swell, env, t)
        t += per * 0.82
    wash = lp(brown, 900) * (0.25 + swell) + 0.15 * bp(RNG.standard_normal(N), 1500, 5000) * swell ** 2
    hum = pad(level=0.25, cutoff=800, octave=-1)
    return norm(loopify(verb(wash + hum, wet=0.3, dry=0.9), EXTRA))


def sfx():
    b = bell(392.0, 6.0, 0.55, beat=0.6)
    write_m4a("bell", norm(verb(b, wet=0.45, dry=0.8), rms_db=-24, peak=0.8))
    t = bell(1318.5, 1.6, 0.25, partials=((1.0, 1.0, 0.6), (2.76, 0.2, 0.3)))
    write_m4a("tick", norm(verb(t, wet=0.35, dry=0.9), rms_db=-28, peak=0.6))
    s = np.zeros(int(3.2 * SR))
    for k, n in enumerate([72, 76, 79, 84]):
        place(s, bell(midi(n), 2.6, 0.3, partials=((1.0, 1.0, 1.2), (2.0, 0.3, 0.6), (3.0, 0.1, 0.3))), 0.12 * k)
    write_m4a("success", norm(verb(s, wet=0.45, dry=0.8), rms_db=-24, peak=0.8))


if __name__ == "__main__":
    for name, fn in [("dawn", dawn), ("keys", keys), ("rain", rain), ("bowls", bowls), ("ocean", ocean)]:
        write_ogg(name, fn())
        print("music", name, flush=True)
    sfx()
    print("sfx done")
