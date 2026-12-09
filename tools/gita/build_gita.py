"""Builds assets/www/data/gita.json for the Dhyan tab.

Sanskrit text: the public-domain verses from the gita/gita dataset (verse.json, Unlicense).
Roman letters: generated here (IAST) from the Sanskrit.
English meanings, chapter names and summaries: written for Aura (meanings_*.txt, chapters.txt).
The dataset's own translations are not used.

usage: python3 build_gita.py path/to/verse.json path/to/gita.json
"""
import glob
import json
import os
import re
import sys

from indic_transliteration import sanscript
from indic_transliteration.sanscript import transliterate

HERE = os.path.dirname(os.path.abspath(__file__))

SPEAKERS = [  # Devanagari header -> code
    ("धृतराष्ट्र उवाच", "d"),
    ("सञ्जय उवाच", "s"),
    ("संजय उवाच", "s"),
    ("अर्जुन उवाच", "a"),
    ("श्री भगवानुवाच", "k"),
    ("श्रीभगवानुवाच", "k"),
]
PREFIX = re.compile(r"^(Krishna|Arjuna|Sanjaya|Dhritarashtra) said:\s*")

CH1_BRIEF = (
    "Blind King Dhritarashtra asks Sanjaya what is happening at Kurukshetra. Duryodhana looks over both "
    "armies and the conch shells sound. Arjuna asks Krishna to place his chariot between the two sides. "
    "Seeing his grandfather Bhishma, his teacher Drona, his cousins and friends ready to fight, he is filled "
    "with grief. He speaks of the harm war brings to families and to society, and sits down in the chariot, "
    "putting his bow aside. Chapter 2 begins with Krishna's reply."
)

# Well-known verses for "Thought for today" (one a day, in this order).
DAILY = """2.47 2.14 6.5 2.20 4.7 9.26 18.66 2.48 3.21 6.26 2.62 12.13 2.70 5.18 6.35 3.35 18.78 2.22 4.38 6.17
2.38 9.22 10.20 15.15 3.19 6.6 2.56 13.28 18.47 9.27 4.8 2.63 5.10 6.32 14.24 17.15 16.21 3.27 18.58 7.7
2.50 12.15 6.19 4.39 9.29 17.16 18.63 2.23 5.22 6.40 10.8 3.30 4.18 17.20 18.65 2.40 12.8 4.34 13.12 11.33""".split()


def clean_sanskrit(text):
    t = text.replace("‍", "")
    t = re.sub(r"।।\s*\d+\.\d+\s*।।?|॥\s*\d+\.\d+\s*॥", "", t)  # verse number marks
    sp = None
    for head, code in SPEAKERS:
        if t.strip().startswith(head):
            sp = code
            t = t.strip()[len(head):]
            break
    # one half-verse per line, ending with a danda
    t = t.replace("\n", " ")
    t = re.sub(r"\s+", " ", t).strip()
    parts = [p.strip() for p in re.split(r"(?<=।)", t) if p.strip()]
    lines = []
    for p in parts:
        p = p.rstrip("।").strip()
        if p:
            lines.append(p)
    if lines:
        lines = [l + " ।" for l in lines[:-1]] + [lines[-1] + " ॥"]
    return sp, lines


def roman(line):
    s = line.replace("।", "").replace("॥", "").strip()
    return transliterate(s, sanscript.DEVANAGARI, sanscript.IAST)


def main(src, out):
    verses = json.load(open(src, encoding="utf-8"))
    verses.sort(key=lambda x: (x["chapter_number"], x["verse_number"]))
    meanings = {}
    for f in sorted(glob.glob(os.path.join(HERE, "meanings_*.txt"))):
        for line in open(f, encoding="utf-8"):
            line = line.strip()
            if not line:
                continue
            ref, text = line.split("|", 1)
            if ref in meanings:
                raise SystemExit(f"duplicate meaning {ref}")
            meanings[ref] = PREFIX.sub("", text.strip())
    chapters = []
    for line in open(os.path.join(HERE, "chapters.txt"), encoding="utf-8"):
        if line.strip():
            n, name, summary = line.strip().split("|", 2)
            chapters.append({"n": int(n), "en": name, "sum": summary})

    out_verses = []
    speaker = "d"
    counts = {}
    for v in verses:
        c, n = v["chapter_number"], v["verse_number"]
        ref = f"{c}.{n}"
        sp, lines = clean_sanskrit(v["text"])
        if sp:
            speaker = sp
        if ref not in meanings:
            raise SystemExit(f"missing meaning {ref}")
        if len(lines) < 2:
            print("short verse", ref, lines)
        out_verses.append([c, n, speaker, "\n".join(lines), "\n".join(roman(l) for l in lines), meanings[ref]])
        counts[c] = counts.get(c, 0) + 1
    extra = set(meanings) - {f"{v[0]}.{v[1]}" for v in out_verses}
    if extra:
        raise SystemExit(f"meanings without a verse: {sorted(extra)[:10]}")

    names = {c["chapter_number"]: c["name"] for c in json.load(open(os.path.join(os.path.dirname(src), "chapters.json"), encoding="utf-8"))}
    for ch in chapters:
        ch["sa"] = names[ch["n"]]
        ch["count"] = counts[ch["n"]]
    refs = {f"{v[0]}.{v[1]}" for v in out_verses}
    for r in DAILY:
        if r not in refs:
            raise SystemExit(f"daily ref {r} not found")
    data = {"v": 1, "chapters": chapters, "ch1brief": CH1_BRIEF, "daily": DAILY, "verses": out_verses}
    with open(out, "w", encoding="utf-8") as fh:
        json.dump(data, fh, ensure_ascii=False, separators=(",", ":"))
    print(f"{len(out_verses)} verses, {len(chapters)} chapters -> {out} ({os.path.getsize(out) // 1024} KB)")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
