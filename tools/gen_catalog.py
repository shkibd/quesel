"""Generate app/src/main/assets/models.json: every downloadable file pinned to an immutable
revision URL with size + SHA-256. Re-run to update; review the diff like code.
Usage: python3 tools/gen_catalog.py"""
import hashlib, json, os, sys, urllib.request, zipfile, io

HF = "https://huggingface.co"
OUT = os.path.join(os.path.dirname(__file__), "..", "app/src/main/assets/models.json")
CACHE = os.environ.get("CATALOG_CACHE", "/tmp/quesel-catalog-cache")
os.makedirs(CACHE, exist_ok=True)

def api(path):
    with urllib.request.urlopen(f"{HF}/api/{path}") as r: return json.load(r)

def sha_of(url):
    key = hashlib.sha1(url.encode()).hexdigest()
    p = os.path.join(CACHE, key)
    if not os.path.exists(p):
        urllib.request.urlretrieve(url, p + ".tmp"); os.rename(p + ".tmp", p)
    h = hashlib.sha256(open(p, "rb").read()).hexdigest()
    return h, os.path.getsize(p)

def hf_files(repo, wanted, rev=None):
    """wanted: {local_name: path_in_repo}; rev: pin a revision (default: the latest)"""
    rev = rev or api(f"models/{repo}")["sha"]
    tree = {f["path"]: f for f in api(f"models/{repo}/tree/{rev}?recursive=true") if f["type"] == "file"}
    files = []
    for name, path in wanted.items():
        f = tree[path]; url = f"{HF}/{repo}/resolve/{rev}/{path}"
        if f.get("lfs"): sha, size = f["lfs"]["oid"], f["lfs"]["size"]
        else: sha, size = sha_of(url)
        files.append({"name": name, "url": url, "sha256": sha, "size": size})
    return files

# Text recognition runs on ncnn: the official PP-OCRv5 weights converted to ncnn by
# qefro/pp-OCRv5-6-ncnn (pinned; checked against the official ONNX models).
# The character dictionary still comes from the official PaddlePaddle repository.
NCNN = "qefro/pp-OCRv5-6-ncnn"; NCNN_REV = "aa770c1e01b22010522bfaebe3f9bc4d239984fc"
packs = [{"id": "ocr-det", "kind": "ocr-det", "title": "Text detection (PP-OCRv5 mobile)",
          "files": hf_files(NCNN, {"det.param": "PP_OCRv5_mobile_det.param", "det.bin": "PP_OCRv5_mobile_det.bin"}, NCNN_REV)}]

SCRIPTS = [  # id, repo, title
    ("latin", "latin_PP-OCRv5_mobile_rec_onnx", "Latin script: English, Polish, German, French, Spanish, Italian, Czech, Turkish, … (32 languages)"),
    ("cjk", "PP-OCRv5_mobile_rec_onnx", "Chinese, Japanese + English"),
    ("cyrillic", "eslav_PP-OCRv5_mobile_rec_onnx", "Cyrillic: Russian, Ukrainian, Belarusian + English"),
    ("korean", "korean_PP-OCRv5_mobile_rec_onnx", "Korean + English"),
    ("arabic", "arabic_PP-OCRv5_mobile_rec_onnx", "Arabic, Persian, Urdu"),
    ("greek", "el_PP-OCRv5_mobile_rec_onnx", "Greek + English"),
    ("thai", "th_PP-OCRv5_mobile_rec_onnx", "Thai + English"),
    ("devanagari", "devanagari_PP-OCRv5_mobile_rec_onnx", "Hindi, Marathi, Nepali (Devanagari)"),
]
NC = {"latin": "latin_PP-OCRv5_mobile_rec", "cjk": "PP_OCRv5_mobile_rec", "cyrillic": "eslav_PP-OCRv5_mobile_rec",
      "korean": "korean_PP-OCRv5_mobile_rec", "arabic": "arabic_PP-OCRv5_mobile_rec", "greek": "el_PP-OCRv5_mobile_rec",
      "thai": "th_PP-OCRv5_mobile_rec", "devanagari": "devanagari_PP-OCRv5_mobile_rec"}
for sid, repo, title in SCRIPTS:
    packs.append({"id": f"ocr-{sid}", "kind": "ocr-rec", "script": sid, "title": title,
                  "files": hf_files(NCNN, {"rec.param": f"{NC[sid]}.param", "rec.bin": f"{NC[sid]}.bin"}, NCNN_REV)
                  + hf_files(f"PaddlePaddle/{repo}", {"rec.yml": "inference.yml"})})

NAMES = {"de": "German", "fr": "French", "es": "Spanish", "it": "Italian", "nl": "Dutch", "pl": "Polish",
         "ru": "Russian", "uk": "Ukrainian", "cs": "Czech", "zh": "Chinese", "ja": "Japanese", "ko": "Korean",
         "ar": "Arabic", "fi": "Finnish", "sv": "Swedish", "da": "Danish", "tr": "Turkish", "hu": "Hungarian",
         "id": "Indonesian", "vi": "Vietnamese", "hi": "Hindi", "th": "Thai", "et": "Estonian", "ro": "Romanian",
         "en": "English", "mul": "Any language"}
PAIRS = ["de-en", "fr-en", "es-en", "it-en", "nl-en", "pl-en", "ru-en", "uk-en", "cs-en", "zh-en", "ja-en",
         "ko-en", "ar-en", "fi-en", "sv-en", "da-en", "tr-en", "hu-en", "id-en", "vi-en", "hi-en", "th-en",
         "et-en", "mul-en", "en-de", "en-fr", "en-es", "en-it", "en-nl", "en-ru", "en-uk", "en-cs", "en-zh",
         "en-ar", "en-fi", "en-sv", "en-da", "en-hu", "en-id", "en-vi", "en-hi", "en-ro"]
for pair in PAIRS:
    s, t = pair.split("-")
    files = hf_files(f"Xenova/opus-mt-{pair}", {
        "encoder.onnx": "onnx/encoder_model_quantized.onnx",
        "decoder.onnx": "onnx/decoder_model_merged_quantized.onnx",
        "source.spm": "source.spm", "vocab.json": "vocab.json",
        "config.json": "config.json", "generation_config.json": "generation_config.json"})
    packs.append({"id": f"mt-{pair}", "kind": "mt", "src": "*" if s == "mul" else s, "tgt": t,
                  "title": f"{NAMES[s]} → {NAMES[t]} (Opus-MT)", "files": files})
    print(pair, sum(f["size"] for f in files) // 2**20, "MB", file=sys.stderr)

# ONNX Runtime engine: the native library only, fetched as one zip entry (HTTP range) from the
# official Maven Central AAR. The Java/JNI bridge of the same version is compiled into the APK.
ORT = "1.32.0"
aar_url = f"https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/{ORT}/onnxruntime-android-{ORT}.aar"
p = os.path.join(CACHE, f"ort-{ORT}.aar")
if not os.path.exists(p): urllib.request.urlretrieve(aar_url, p)
abis = {}
with zipfile.ZipFile(p) as z:
    for abi in ("arm64-v8a", "x86_64"):
        e = f"jni/{abi}/libonnxruntime.so"; data = z.read(e)
        abis[abi] = {"entry": e, "sha256": hashlib.sha256(data).hexdigest(), "size": len(data),
                     "csize": z.getinfo(e).compress_size}
runtime = {"version": ORT, "url": aar_url, "aar_sha256": hashlib.sha256(open(p, "rb").read()).hexdigest(), "abis": abis}

json.dump({"version": 1, "runtime": runtime, "packs": packs}, open(OUT, "w"), indent=1, ensure_ascii=False)
print("wrote", OUT, len(packs), "packs", file=sys.stderr)
