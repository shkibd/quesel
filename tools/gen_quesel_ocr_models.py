"""Generate app/src/main/assets/quesel-ocr-models.tsv: the archives of one quesel-ocr model release and
every file in them, with sizes and SHA-256. Re-run for a new release; review the diff like code.
Usage: python3 -I tools/gen_quesel_ocr_models.py models-2026.12.22.2"""
import hashlib, io, json, os, sys, urllib.request, zipfile

REPO = "shkibd/quesel-ocr"
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets/quesel-ocr-models.tsv")


def get(url):
    with urllib.request.urlopen(url) as r:
        return r.read()


def main(tag):
    m = json.loads(get(f"https://raw.githubusercontent.com/{REPO}/{tag}/models/manifest.json"))
    if m["format"] != 1 or m["release_tag"] != tag:
        sys.exit(f"unexpected manifest: format {m['format']}, release {m['release_tag']}")
    base = f"https://github.com/{REPO}/releases/download/{tag}/"
    out = [f"release\t{base}"]

    def archive(a, folder, files):
        out.append(f"zip\t{a['archive_size']}\t{a['archive_sha256']}\t{a['archive']}\t{folder}")
        out.extend(f"{size}\t{sha}\t{folder}/{path}" for path, size, sha in files)

    # The manifest gives the profiles' checksums but not their sizes.
    p = m["profiles_archive"]
    data = get(base + p["archive"])
    if hashlib.sha256(data).hexdigest() != p["archive_sha256"]:
        sys.exit("profiles archive does not match the manifest")
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        files = []
        for name, info in m["profiles"].items():
            text = z.read(f"{name}.txt")
            if hashlib.sha256(text).hexdigest() != info["sha256"]:
                sys.exit(f"profile {name} does not match the manifest")
            files.append((f"{name}.txt", len(text), info["sha256"]))
    archive(p, "profiles", files)
    # What the smallest profile needs comes first, so a cancelled download is useful early.
    for a in sorted(m["models"], key=lambda a: (not a["required"], a["name"])):
        archive(a, f"models/{a['name']}", [(f["path"], f["size"], f["sha256"]) for f in a["files"]])
    with open(OUT, "w") as f:
        f.write("\n".join(out) + "\n")
    print(f"{len(m['models']) + 1} archives, {sum(int(l.split(chr(9))[1]) for l in out if l.startswith('zip'))} bytes")


if __name__ == "__main__":
    main(sys.argv[1])
