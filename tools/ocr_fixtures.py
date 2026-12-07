"""Render synthetic screenshot-like OCR fixtures with known ground truth (desktop only).
Usage: python ocr_fixtures.py <out_dir>"""
import json, sys, os
from PIL import Image, ImageDraw, ImageFont

out = sys.argv[1]; os.makedirs(out, exist_ok=True)
SANS = "/usr/share/fonts/noto/NotoSans-Regular.ttf"
BOLD = "/usr/share/fonts/noto/NotoSans-Bold.ttf"
cases = [
    ("light_ui", (1080, 900), (255, 255, 255), (20, 20, 20), [
        (40, 40, BOLD, 56, "Settings"),
        (40, 150, SANS, 40, "Network rules per feature"),
        (40, 220, SANS, 32, "Wi-Fi only downloads are enabled."),
        (40, 300, SANS, 36, "Zażółć gęślą jaźń 2026"),
        (40, 380, SANS, 30, "Price: 1,234.56 EUR (incl. VAT)"),
        (40, 460, SANS, 28, "Contact: hello@example.org"),
        (600, 600, SANS, 34, "Right column"),
        (40, 700, SANS, 24, "Small footnote text at the bottom"),
    ]),
    ("dark_ui", (1080, 600), (18, 18, 24), (235, 235, 240), [
        (60, 60, BOLD, 48, "Dark mode title"),
        (60, 160, SANS, 34, "Straße und Übermut"),
        (60, 240, SANS, 30, "Ceci est une phrase en français."),
        (60, 320, SANS, 30, "Read more at example.org/docs"),
    ]),
    ("colored", (900, 400), (30, 90, 200), (255, 230, 0), [
        (50, 60, BOLD, 64, "SALE -50%"),
        (50, 200, SANS, 36, "Only until Friday"),
    ]),
]
manifest = []
for name, size, bg, fg, lines in cases:
    im = Image.new("RGB", size, bg); d = ImageDraw.Draw(im)
    items = []
    for x, y, font, px, text in lines:
        f = ImageFont.truetype(font, px)
        d.text((x, y), text, font=f, fill=fg)
        l, t, r, b = d.textbbox((x, y), text, font=f)
        items.append({"text": text, "box": [l, t, r, b]})
    im.save(f"{out}/{name}.png")
    manifest.append({"image": f"{name}.png", "lines": items})
json.dump(manifest, open(f"{out}/manifest.json", "w"), ensure_ascii=False, indent=1)
print("ok", len(manifest))
