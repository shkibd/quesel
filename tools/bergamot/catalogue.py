#!/usr/bin/env python3
"""Writes the Firefox Translations (Bergamot) packs into app/src/main/assets/models.json.

Source: Mozilla's public Remote Settings collection `translations-models`, the same one Firefox
reads. For every language pair with English on one side it picks the model set Firefox for
Android release would use (records without a filter, or filtered to Android) at its newest
version, and pins each file by its immutable CDN URL and SHA-256. The model files are
distributed by Mozilla under MPL-2.0.

    tools/bergamot/catalogue.py            # rewrite the "bt-*" packs in models.json
    tools/bergamot/catalogue.py --list     # print what would be written
"""
import json
import os
import re
import sys
import urllib.request

RECORDS = "https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/translations-models/records"
SERVER = "https://firefox.settings.services.mozilla.com/v1/"
ANDROID_RELEASE = {"", "env.appinfo.OS == 'Android'"}
MODELS_JSON = os.path.join(os.path.dirname(__file__), "..", "..", "app", "src", "main", "assets", "models.json")

NAMES = {
    "af": "Afrikaans", "ar": "Arabic", "az": "Azerbaijani", "be": "Belarusian", "bg": "Bulgarian", "bn": "Bengali",
    "bs": "Bosnian", "ca": "Catalan", "cs": "Czech", "da": "Danish", "de": "German", "el": "Greek", "en": "English",
    "es": "Spanish", "et": "Estonian", "eu": "Basque", "fa": "Persian", "fi": "Finnish", "fr": "French",
    "gl": "Galician", "gu": "Gujarati", "he": "Hebrew", "hi": "Hindi", "hr": "Croatian", "hu": "Hungarian",
    "id": "Indonesian", "is": "Icelandic", "it": "Italian", "ja": "Japanese", "kn": "Kannada", "ko": "Korean",
    "lt": "Lithuanian", "lv": "Latvian", "ml": "Malayalam", "mr": "Marathi", "ms": "Malay", "mt": "Maltese",
    "nb": "Norwegian Bokmål", "nl": "Dutch", "nn": "Norwegian Nynorsk", "pl": "Polish", "pt": "Portuguese",
    "ro": "Romanian", "ru": "Russian", "sk": "Slovak", "sl": "Slovenian", "sq": "Albanian", "sr": "Serbian",
    "sv": "Swedish", "ta": "Tamil", "te": "Telugu", "th": "Thai", "tl": "Tagalog", "tr": "Turkish",
    "ug": "Uyghur", "uk": "Ukrainian", "ur": "Urdu", "vi": "Vietnamese", "zh-Hans": "Chinese (Simplified)",
    "zh-Hant": "Chinese (Traditional)",
}
# Language codes as the platform's language detection reports them.
APP_CODE = {"zh-Hans": "zh", "zh-Hant": "zh-Hant", "nb": "no"}


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "quesel-catalogue"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return json.load(r)


def version_key(v):
    m = re.match(r"^(\d+)\.(\d+)(?:([ab])(\d+))?$", v)
    return (int(m[1]), int(m[2]), m[3] is None, int(m[4] or 0)) if m else (0, 0, False, 0)


def packs():
    base = get(SERVER)["capabilities"]["attachments"]["base_url"]
    groups = {}
    for r in get(RECORDS)["data"]:
        if r.get("filter_expression", "").strip() not in {f.strip() for f in ANDROID_RELEASE}:
            continue
        groups.setdefault((r["fromLang"], r["toLang"], r["version"]), {})[r["fileType"]] = r
    best = {}
    for (src, tgt, ver), files in groups.items():
        if "en" not in (src, tgt) or "model" not in files or "lex" not in files:
            continue
        if not ("vocab" in files or ("srcvocab" in files and "trgvocab" in files)):
            continue
        if version_key(ver)[2] is False:  # alpha / beta
            continue
        cur = best.get((src, tgt))
        if cur is None or version_key(ver) > version_key(cur[0]):
            best[(src, tgt)] = (ver, files)
    out = []
    for (src, tgt), (ver, files) in sorted(best.items()):
        names = {"model": "model.bin", "lex": "lex.s2t.bin", "vocab": "vocab.spm", "srcvocab": "srcvocab.spm", "trgvocab": "trgvocab.spm"}
        fl = [{"name": names[t], "url": base + f["attachment"]["location"], "sha256": f["attachment"]["hash"],
               "size": f["attachment"]["size"]} for t, f in files.items() if t in names]
        out.append({"id": f"bt-{src}-{tgt}", "kind": "mt", "engine": "bergamot",
                    "title": f"{NAMES.get(src, src)} → {NAMES.get(tgt, tgt)}",
                    "src": APP_CODE.get(src, src), "tgt": APP_CODE.get(tgt, tgt), "version": ver,
                    "files": sorted(fl, key=lambda f: f["name"])})
    return out


def main():
    bt = packs()
    if "--list" in sys.argv:
        for p in bt:
            print(f'{p["id"]:14s} {p["version"]:5s} {sum(f["size"] for f in p["files"]) / 1e6:6.1f} MB  {p["title"]}')
        print(len(bt), "packs")
        return
    with open(MODELS_JSON, encoding="utf-8") as f:
        cat = json.load(f)
    others = [p for p in cat["packs"] if not p["id"].startswith("bt-")]
    first_mt = next((i for i, p in enumerate(others) if p["kind"] == "mt"), len(others))
    cat["packs"] = others[:first_mt] + bt + others[first_mt:]  # Bergamot before Opus-MT: routes prefer it
    with open(MODELS_JSON, "w", encoding="utf-8") as f:
        json.dump(cat, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(bt)} Bergamot packs written")


if __name__ == "__main__":
    main()
