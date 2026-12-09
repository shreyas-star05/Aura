"""Crops the public-domain prints used on the Dhyan screens.

Source: Wellcome Collection chromolithographs (19th century), Public Domain Mark, downloaded at
2400 px wide from https://iiif.wellcomecollection.org/image/<ID>/full/2400,/0/default.jpg

usage: python3 make_dhyan_images.py <folder with <key>_<ID>.jpg files> <out folder>
"""
import glob
import os
import sys

from PIL import Image, ImageEnhance

# key: (source key, centre x, centre y, side as a fraction of the width)
SQUARES = {
    "sitaram": ("sitaram", .52, .36, .48),
    "hanuman": ("hanuman", .835, .47, .32),
    "hari": ("hanuman", .50, .36, .42),
    "radha": ("radha", .50, .31, .56),
    "harekrishna": ("harekrishna", .47, .36, .54),
    "shiva": ("shiva", .53, .30, .50),
    "ganesha": ("ganesha", .56, .385, .70),
}
SIDE = 480


def main(src, out):
    os.makedirs(out, exist_ok=True)
    files = {os.path.basename(p).split("_")[0]: p for p in glob.glob(os.path.join(src, "*.jpg"))}
    for key, (s, cx, cy, frac) in SQUARES.items():
        im = Image.open(files[s]).convert("RGB")
        W, H = im.size
        side = int(W * frac)
        x0 = max(0, min(W - side, int(cx * W - side / 2)))
        y0 = max(0, min(H - side, int(cy * H - side / 2)))
        c = im.crop((x0, y0, x0 + side, y0 + side)).resize((SIDE, SIDE), Image.LANCZOS)
        c = ImageEnhance.Color(c).enhance(1.06)
        c.save(os.path.join(out, f"{key}.jpg"), quality=84, optimize=True, progressive=True)
    # The Gita card: Krishna and Arjuna on the chariot, without the printed caption.
    im = Image.open(files["gita"]).convert("RGB")
    W, H = im.size
    box = (int(.047 * W), int(.075 * H), int(.965 * W), int(.79 * H))
    g = im.crop(box)
    g = g.resize((800, int(800 * g.height / g.width)), Image.LANCZOS)
    g.save(os.path.join(out, "gita.jpg"), quality=80, optimize=True, progressive=True)
    for f in sorted(os.listdir(out)):
        print(f, os.path.getsize(os.path.join(out, f)) // 1024, "KB")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
