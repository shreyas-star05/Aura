"""Finds free-to-use nature recordings (public domain / CC0 / CC BY) and saves small previews plus their details.

Phase 1 (no spec file): search + previews. Phase 2 (tools/sound_cuts.json present): cut the chosen parts at full quality.
"""
import html, json, os, re, subprocess, sys, urllib.parse, urllib.request

UA = "AuraAppBuilder/1.0 (https://github.com/shreyas-star05/Aura; finding public-domain nature sounds)"
OUT = "out"
os.makedirs(f"{OUT}/prev", exist_ok=True)
os.makedirs(f"{OUT}/src", exist_ok=True)


def get(url, timeout=120):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def probe(path):
    try:
        out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration,bit_rate:stream=sample_rate,channels,codec_name",
                              "-of", "json", path], capture_output=True, text=True, timeout=60).stdout
        j = json.loads(out)
        st = next((s for s in j.get("streams", []) if s.get("sample_rate")), {})
        return {"dur": float(j["format"].get("duration", 0) or 0), "br": int(j["format"].get("bit_rate", 0) or 0),
                "sr": int(st.get("sample_rate", 0) or 0), "ch": int(st.get("channels", 0) or 0), "codec": st.get("codec_name", "")}
    except Exception as e:
        return {"dur": 0, "err": str(e)}


NPS = {
    "nps_rain": "https://www.nps.gov/nps-audiovideo/legacy/mp3/nri/avElement/nri-RainDEPO.mp3",
    "nps_ocean": "https://www.nps.gov/nps-audiovideo/legacy/mp3/nri/avElement/nri-OceanOlympicNP.mp3",
    "nps_stream": "https://www.nps.gov/nps-audiovideo/legacy/mp3/nri/avElement/nri-StreamMUWO.mp3",
    "nps_crickets": "https://www.nps.gov/nps-audiovideo/legacy/mp3/nri/avElement/nri-Cricket.mp3",
    "nps_dawn": "https://www.nps.gov/nps-audiovideo/legacy/mp3/nri/avElement/nri-DawnchorusinAmphitheater.mp3",
    "nps_thunder": "https://www.nps.gov/nps-audiovideo/legacy/mp3/nri/avElement/nri-Thunder.mp3",
}
QUERIES2 = {
    "ocean": ["Golven zee", "Branding", "zee golven strand", "Meeresrauschen", "Brandung", "waves crashing beach", "seashore ambience", "surf ambience"],
    "stream": ["Beek", "Kabbelend water", "Waterval", "Bachlauf", "Bach Wasser", "babbling brook", "mountain stream", "river ambience"],
    "wind": ["Wind in de bomen", "Ritselende bladeren", "Blätterrauschen", "rustling leaves", "wind in trees", "breeze leaves"],
    "rain": ["Regen", "Regen auf", "monsoon rain", "rain India", "rain on leaves"],
    "birds": ["Bos vogels", "Waldgeräusche", "forest ambience morning", "jungle ambience"],
    "night": ["Krekels", "night ambience India", "frogs crickets night"],
}
QUERIES = {
    "rain": ["rain ambience", "rain sound", "light rain", "rain on roof", "heavy rain", "rain recording"],
    "thunder": ["thunderstorm", "thunder rain"],
    "ocean": ["ocean waves", "sea waves", "surf beach waves", "waves shore"],
    "stream": ["stream water", "brook", "creek water", "river water flowing", "waterfall"],
    "birds": ["birdsong morning", "dawn chorus", "forest birds", "forest ambience", "birds singing"],
    "night": ["crickets night", "night ambience insects", "frogs night", "crickets"],
    "wind": ["wind sound", "wind howling", "wind in trees", "wind blowing"],
    "fire": ["campfire crackling", "fireplace fire", "fire crackling"],
}
SKIP = re.compile(r"LL-Q|pronunc|spoken|^File:En-|^File:De-|^File:Fr-|song|music|\.mid|\bsings?\b|lyrics|poem|speech|interview|lecture|anthem|piano|guitar|orchestra|radio|news|audiobook|librivox", re.I)
OK_LIC = re.compile(r"^(cc0|public domain|pd\b|pd-|cc by [1-4]\.0|cc by-sa [1-4]\.0|cc by [1-4]\.0 [a-z]+|cc by-sa [1-4]\.0 [a-z]+|cc-by|cc-by-sa)", re.I)


def clean(s):
    return re.sub(r"\s+", " ", html.unescape(re.sub(r"<[^>]+>", "", s or ""))).strip()


def phase1(queries=None, skip_titles=(), nps=True):
    cands = []
    for cid, url in (NPS.items() if nps else []):
        try:
            p = f"{OUT}/src/{cid}.mp3"
            open(p, "wb").write(get(url))
            info = probe(p)
            cands.append({"id": cid, "cat": cid.split("_")[1], "title": cid, "url": url, "license": "Public domain (US National Park Service)",
                          "artist": "NPS", **info, "bytes": os.path.getsize(p)})
        except Exception as e:
            print("NPS failed", cid, e)
    seen = set(skip_titles)
    for cat, qs in (queries or QUERIES).items():
        found = []
        for q in qs:
            api = "https://commons.wikimedia.org/w/api.php?" + urllib.parse.urlencode({
                "action": "query", "generator": "search", "gsrsearch": f"{q} filetype:audio", "gsrnamespace": 6, "gsrlimit": 40,
                "prop": "imageinfo", "iiprop": "url|size|mime|extmetadata", "iiextmetadatafilter": "LicenseShortName|Artist|ImageDescription",
                "format": "json"})
            try:
                data = json.loads(get(api))
            except Exception as e:
                print("search failed", q, e)
                continue
            for pg in (data.get("query", {}).get("pages", {}) or {}).values():
                t = pg.get("title", "")
                ii = (pg.get("imageinfo") or [{}])[0]
                md = ii.get("extmetadata", {})
                lic = clean(md.get("LicenseShortName", {}).get("value", ""))
                if t in seen or SKIP.search(t) or not OK_LIC.search(lic) or ii.get("size", 0) > 90_000_000 or ii.get("size", 0) < 150_000:
                    continue
                seen.add(t)
                found.append({"cat": cat, "title": t, "url": ii.get("url"), "page": ii.get("descriptionurl"), "license": lic,
                              "artist": clean(md.get("Artist", {}).get("value", ""))[:120],
                              "desc": clean(md.get("ImageDescription", {}).get("value", ""))[:300], "bytes": ii.get("size", 0)})
        found.sort(key=lambda x: -x["bytes"])
        for i, f in enumerate(found[:12]):
            f["id"] = f"{cat}_{i:02d}" if queries is None else f"{cat}_b{i:02d}"
            ext = os.path.splitext(f["url"])[1].lower() or ".bin"
            p = f"{OUT}/src/{f['id']}{ext}"
            try:
                open(p, "wb").write(get(f["url"], timeout=300))
            except Exception as e:
                print("download failed", f["title"], e)
                continue
            f.update(probe(p))
            cands.append(f)
    # Small previews to choose from (mono, 22 kHz, first 4 minutes).
    for c in cands:
        src = next((f"{OUT}/src/{n}" for n in os.listdir(f"{OUT}/src") if n.startswith(c["id"] + ".")), None)
        if not src or c.get("dur", 0) < 20:
            c["preview"] = None
            continue
        prev = f"{OUT}/prev/{c['id']}.ogg"
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", src, "-t", "240", "-ac", "1", "-ar", "22050", "-c:a", "libvorbis", "-q:a", "2", prev])
        c["preview"] = os.path.basename(prev) if os.path.exists(prev) else None
    json.dump(cands, open(f"{OUT}/candidates.json", "w"), indent=1)
    # Keep the branch small: no full-size originals in phase 1.
    subprocess.run(["rm", "-rf", f"{OUT}/src"])
    print(len(cands), "candidates")


def phase2(spec):
    """Cut each chosen part at full quality (Ogg Vorbis q8, original rate/channels)."""
    os.makedirs(f"{OUT}/cuts", exist_ok=True)
    for c in spec:
        p = f"{OUT}/src/{c['name']}{os.path.splitext(c['url'])[1].lower()}"
        open(p, "wb").write(get(c["url"], timeout=300))
        args = ["ffmpeg", "-loglevel", "error", "-y", "-ss", str(c["start"]), "-i", p, "-t", str(c["len"])]
        if c.get("mono"):
            args += ["-ac", "1"]
        args += ["-ar", "44100", "-c:a", "flac", f"{OUT}/cuts/{c['name']}.flac"]
        subprocess.run(args)
        print(c["name"], probe(f"{OUT}/cuts/{c['name']}.flac"))
    subprocess.run(["rm", "-rf", f"{OUT}/src"])


if os.path.exists("tools/sound_cuts.json"):
    phase2(json.load(open("tools/sound_cuts.json")))
elif os.path.exists("tools/seen_titles.json"):
    phase1(QUERIES2, json.load(open("tools/seen_titles.json")), nps=False)
else:
    phase1()
