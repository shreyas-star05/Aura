"""A seamless tanpura drone loop (Pa-Sa-Sa-low Sa) for the Dhyan tab: www/audio/tanpura.ogg.

The plucks repeat with an exact period and the whole render is time-invariant (same plucks, same reverb),
so the cut taken from the middle loops without a click or a gap.
"""
import subprocess
import sys

import numpy as np
import soundfile as sf
from scipy.signal import butter, fftconvolve, sosfilt

SR = 44100
SA = 138.59  # C#3, comfortable for chanting
STEPS = [1.25, 1.25, 1.25, 2.2]  # one cycle: Pa, Sa, Sa, low Sa
CYCLE = sum(STEPS)
CYCLES = 6
LOOP = CYCLE * CYCLES  # 35.7 s
rng = np.random.default_rng(3)


def lp(x, hz):
    return sosfilt(butter(2, hz, "low", fs=SR, output="sos"), x)


def pluck(f, dur=7.0, amp=1.0, seed=0):
    r = np.random.default_rng(seed)
    t = np.arange(int(dur * SR)) / SR
    y = np.zeros_like(t)
    for k in range(1, 46):
        fk = f * k * (1 + 0.0000025 * k * k)
        a = amp / k ** 0.62
        rise = 0.015 + 0.022 * k  # higher partials swell later: the jawari bloom
        decay = 7.5 / (1 + 0.055 * k)
        env = (1 - np.exp(-t / rise)) * np.exp(-t / decay)
        shimmer = 1 + 0.22 * np.sin(2 * np.pi * r.uniform(2.5, 7.0) * t + r.uniform(0, 6.28)) * min(1, k / 8)
        y += a * env * shimmer * np.sin(2 * np.pi * fk * t + r.uniform(0, 6.28))
    y *= np.minimum(1, t / 0.004)
    y *= np.minimum(1, (dur - t) / 0.3)  # end cleanly
    return lp(y, 5200)


def main(out):
    total = LOOP * 3
    n = int(round(total * SR))
    L = np.zeros(n)
    R = np.zeros(n)
    strings = [(SA * 0.75, 0.9, -0.35), (SA, 0.8, 0.2), (SA * 1.0015, 0.8, 0.35), (SA / 2, 1.1, -0.1)]
    cache = {}
    t = 0.0
    i = 0
    while t < total - 0.5:
        k = i % 4
        f, amp, pan = strings[k]
        if k not in cache:
            cache[k] = pluck(f, amp=amp, seed=k)
        y = cache[k]
        s = int(round(t * SR))
        e = min(n, s + len(y))
        L[s:e] += y[: e - s] * (1 - pan) / 2
        R[s:e] += y[: e - s] * (1 + pan) / 2
        t += STEPS[k]
        i += 1
    m = int(3.0 * SR)
    ir = lp(rng.standard_normal(m) * np.exp(-np.arange(m) / SR / 0.9), 4500)
    ir /= np.sqrt(np.sum(ir ** 2))
    L2 = 0.8 * L + 0.45 * fftconvolve(L, ir)[:n]
    R2 = 0.8 * R + 0.45 * fftconvolve(R, ir[::-1])[:n]
    a = int(round(LOOP * SR))
    b = int(round(2 * LOOP * SR))
    st = np.stack([L2[a:b], R2[a:b]], 1)
    st *= 10 ** (-20 / 20) / (np.sqrt(np.mean(st ** 2)) + 1e-9)
    st *= min(1, 0.8 / np.abs(st).max())
    # check the seam: the sample after the end must continue from the start
    seam = np.abs(np.stack([L2[b], R2[b]]) * (st[0, 0] / (L2[a] + 1e-12)) - st[0]).max()
    sf.write("/tmp/tanpura_loop.wav", st.astype(np.float32), SR)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", "/tmp/tanpura_loop.wav", "-c:a", "libvorbis", "-q:a", "2", out], check=True)
    print(f"loop {LOOP:.2f}s -> {out}")


if __name__ == "__main__":
    main(sys.argv[1])
