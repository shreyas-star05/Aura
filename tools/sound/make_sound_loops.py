# Run from a folder holding cutsrepo/cuts/*.flac (made by fetch_sounds.py phase 2 with sound_cuts.json); writes loops/*.ogg.
# Seamless loops: soften startling peaks, blend the end into the start, level to -20 LUFS, Ogg Vorbis.
import numpy as np, soundfile as sf, pyloudnorm as pyln, subprocess, json
SR = 44100
PLAN = {  # name: (cut, loop seconds, crossfade seconds, soften peaks above median by dB (None = no), ratio)
    "rain": ("rain", 80, 6, None, 1),
    "thunder": ("thunder_b", 80, 6, 9, 3.0),
    "ocean": ("ocean", 80, 8, None, 1),
    "stream": ("stream", 80, 6, None, 1),
    "forest": ("forest", 80, 6, 9, 2.5),
    "night": ("night", 80, 6, None, 1),
}

def soften(x, above, ratio):
    """A slow, look-ahead compressor on loudness peaks (e.g. thunder claps, a close bird) so nothing startles."""
    m = x.mean(1)
    fr = int(0.01 * SR)
    n = len(m) // fr
    e = 20 * np.log10(np.sqrt((m[:n * fr].reshape(n, fr) ** 2).mean(1)) + 1e-9)
    # 30 ms RMS
    e = 10 * np.log10(np.convolve(10 ** (e / 10), np.ones(3) / 3, mode="same") + 1e-12)
    thr = np.median(e) + above
    want = np.minimum(0, -(e - thr) * (1 - 1 / ratio))
    want = np.minimum(want, np.roll(want, -2))  # 20 ms look-ahead
    g = np.zeros(n); cur = 0.0
    for i in range(n):
        a = 0.5 if want[i] < cur else 0.025  # fast to duck (~15 ms), slow to recover (~400 ms)
        cur += (want[i] - cur) * a
        g[i] = cur
    gs = np.repeat(10 ** (g / 20), fr)
    gs = np.concatenate([gs, np.full(len(m) - len(gs), gs[-1])])
    return x * gs[:, None], float(-g.min())

out = {}
for name, (cut, L, X, above, ratio) in PLAN.items():
    x, sr = sf.read(f"cutsrepo/cuts/{cut}.flac", always_2d=True)
    assert sr == SR
    x = x[: int((L + X) * SR) + SR]
    red = 0.0
    if above is not None:
        x, red = soften(x, above, ratio)
    Ln, Xn = int(L * SR), int(X * SR)
    s = x[: Ln + Xn]
    j = np.arange(Xn) / Xn
    head = s[Ln:Ln + Xn] * np.cos(np.pi * j / 2)[:, None] + s[:Xn] * np.sin(np.pi * j / 2)[:, None]
    r = np.concatenate([head, s[Xn:Ln]])
    # level to -20 LUFS, keep peaks under -1 dBFS
    lufs = pyln.Meter(SR).integrated_loudness(r)
    r = r * 10 ** ((-20 - lufs) / 20)
    pk = np.abs(r).max()
    if pk > 0.89:
        r = np.sign(r) * np.where(np.abs(r) < 0.7, np.abs(r), 0.7 + 0.19 * np.tanh((np.abs(r) - 0.7) / 0.19))
    # check the joins: the step across the loop point vs ordinary steps, and the loudness around it
    d = np.abs(np.diff(np.concatenate([r[-2000:], r[:2000]]), axis=0)).max()
    typ = np.percentile(np.abs(np.diff(r, axis=0)), 99.9)
    win = int(0.25 * SR)
    around = 20 * np.log10(np.sqrt((np.concatenate([r[-win:], r[:win]]) ** 2).mean()))
    body = 20 * np.log10(np.sqrt((r ** 2).mean()))
    sf.write(f"loops/{name}.wav", r, SR, subtype="PCM_16")
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", f"loops/{name}.wav", "-c:a", "libvorbis", "-q:a", "4", f"loops/{name}.ogg"])
    sz = __import__("os").path.getsize(f"loops/{name}.ogg")
    out[name] = {"cut": cut, "lufs_before": round(lufs, 1), "softened_db": round(red, 1)}
    print(f"{name:<8} {len(r)/SR:4.0f}s  levelled from {lufs:6.1f} LUFS  peaks softened by up to {red:4.1f} dB  "
          f"join step {d:.3f} (normal up to {typ:.3f})  loudness at join {around - body:+.1f} dB  ogg {sz/1e6:.2f} MB")
json.dump(out, open("loops/levels.json", "w"), indent=1)
