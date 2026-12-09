"""Downloads the chosen public-domain prints (Wellcome Collection, Public Domain Mark) at high resolution."""
import json, os, urllib.request
IDS = {
    "sitaram": "V0045046", "hanuman": "V0045076", "radha": "V0045038", "harekrishna": "V0045087",
    "shiva": "V0045136", "ganesha": "V0044933", "gita": "V0045044",
}
os.makedirs("out", exist_ok=True)
for key, iid in IDS.items():
    url = f"https://iiif.wellcomecollection.org/image/{iid}/full/2400,/0/default.jpg"
    try:
        urllib.request.urlretrieve(url, f"out/{key}_{iid}.jpg")
        print("ok", key, os.path.getsize(f"out/{key}_{iid}.jpg"))
    except Exception as e:
        print("failed", key, e)
json.dump(IDS, open("out/ids.json", "w"))
