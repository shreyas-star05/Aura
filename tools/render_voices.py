"""Pre-render the built-in affirmations and spoken prompts in every AI voice.

Uses the same offline engine (sherpa-onnx 1.13.8 + Kokoro v1.0 int8) and settings as the app,
so built-in lines and lines you add on the phone sound the same.

    python3 tools/render_voices.py <kokoro_dir> [voice_key ...]

Writes app/src/main/assets/audio/voice/<voice>/<id>.m4a
"""
import json
import os
import subprocess
import sys
import tempfile

import numpy as np
import sherpa_onnx
import soundfile as sf

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CONTENT = os.path.join(ROOT, "app/src/main/assets/www/data/content.json")
OUT = os.path.join(ROOT, "app/src/main/assets/audio/voice")


def engine(d):
    cfg = sherpa_onnx.OfflineTtsConfig(
        model=sherpa_onnx.OfflineTtsModelConfig(
            kokoro=sherpa_onnx.OfflineTtsKokoroModelConfig(
                model=f"{d}/model.int8.onnx", voices=f"{d}/voices.bin", tokens=f"{d}/tokens.txt",
                data_dir=f"{d}/espeak-ng-data", lexicon=f"{d}/lexicon-us-en.txt", lang="en-us"),
            num_threads=2, provider="cpu"),
        max_num_sentences=1)
    assert cfg.validate()
    return sherpa_onnx.OfflineTts(cfg)


def tidy(x, sr):
    """Trim silence, add a little air, even out loudness."""
    x = np.asarray(x, dtype=np.float32)
    idx = np.where(np.abs(x) > 0.006)[0]
    if len(idx):
        x = x[max(0, idx[0] - int(0.02 * sr)): idx[-1] + int(0.08 * sr)]
    x = np.concatenate([np.zeros(int(0.06 * sr), np.float32), x, np.zeros(int(0.22 * sr), np.float32)])
    rms = float(np.sqrt(np.mean(x ** 2))) + 1e-9
    x *= (10 ** (-20 / 20)) / rms
    peak = float(np.abs(x).max())
    if peak > 0.89:
        x *= 0.89 / peak
    return x


def main():
    kdir = sys.argv[1]
    content = json.load(open(CONTENT))
    want = set(sys.argv[2:])
    items = [(l["id"], l["text"]) for l in content["lines"]] + list(content["prompts"].items())
    tts = engine(kdir)
    for v in content["voices"]:
        if want and v["key"] not in want:
            continue
        d = os.path.join(OUT, v["key"])
        os.makedirs(d, exist_ok=True)
        for cid, text in items:
            dst = os.path.join(d, f"{cid}.m4a")
            if os.path.exists(dst):
                continue
            a = tts.generate(text, sid=v["sid"], speed=content["speed"])
            x = tidy(a.samples, a.sample_rate)
            with tempfile.NamedTemporaryFile(suffix=".wav") as tmp:
                sf.write(tmp.name, x, a.sample_rate)
                subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", tmp.name, "-ac", "1", "-c:a", "aac",
                                "-b:a", "56k", "-movflags", "+faststart", dst], check=True)
            print(v["key"], cid, round(len(x) / a.sample_rate, 2), flush=True)


if __name__ == "__main__":
    main()
