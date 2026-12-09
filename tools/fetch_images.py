"""Finds public-domain prints in the Wellcome Collection and saves candidates for the Dhyan screens."""
import json, os, urllib.parse, urllib.request
QUERIES = {
    "hanuman": "Hanuman chromolithograph",
    "ganesha": "Ganesha chromolithograph",
    "shiva": "Shiva Parvati chromolithograph",
    "ram": "Rama Sita enthroned chromolithograph",
    "radha": "Krishna Radha chromolithograph",
    "gita": "Arjuna Krishna Gita chromolithograph",
    "gayatri": "Gayatri chromolithograph",
    "vithoba": "Vithoba chromolithograph",
    "krishna": "Krishna flute chromolithograph",
}
OK = {"pdm", "cc-0", "cc-by"}
os.makedirs("out", exist_ok=True)
meta = []
for key, q in QUERIES.items():
    url = "https://api.wellcomecollection.org/catalogue/v2/works?" + urllib.parse.urlencode({"query": q, "pageSize": 12})
    try:
        data = json.load(urllib.request.urlopen(url, timeout=60))
    except Exception as e:
        print("query failed", q, e); continue
    n = 0
    for w in data.get("results", []):
        th = w.get("thumbnail") or {}
        lic = (th.get("license") or {}).get("id")
        if not th.get("url") or lic not in OK:
            continue
        base = th["url"].split("/full/")[0]
        img = f"{base}/full/1000,/0/default.jpg"
        name = f"{key}_{n:02d}_{w['id']}.jpg"
        try:
            urllib.request.urlretrieve(img, os.path.join("out", name))
        except Exception as e:
            print("download failed", img, e); continue
        meta.append({"file": name, "work": w["id"], "title": w.get("title"), "license": lic, "image": img})
        n += 1
        if n >= 6:
            break
    print(key, n)
json.dump(meta, open("out/meta.json", "w"), indent=1, ensure_ascii=False)
