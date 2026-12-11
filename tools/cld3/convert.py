#!/usr/bin/env python3
"""Convert Google CLD3's trained parameters into one binary asset.

Usage (from the repository root, upstream checkout outside the tree):

    timeout 120 python3 tools/cld3/convert.py --upstream /path/to/google-cld3 \
        --out app/src/main/assets/langid/cld3.bin

The output is deterministic: the same upstream sources give the same bytes.
The asset holds the exact network weights (uint8 embeddings with the upstream
float16 scales, float32 hidden and softmax layers) and the language list.
See tools/cld3/README.md for the layout and the pinned commit.
"""

import argparse
import hashlib
import re
import struct
import sys
from pathlib import Path

COMMENT = re.compile(r"//[^\n]*")


def read(path):
    with open(path, encoding="utf-8") as source:
        return source.read()


def array_tokens(text, name):
    match = re.search(r"\b%s\[\]\s*=\s*\{" % re.escape(name), text)
    if match is None:
        raise SystemExit("missing array " + name)
    body = COMMENT.sub("", text[match.end():text.index("};", match.end())])
    return re.findall(
        r"[-+]?(?:0[xX][0-9a-fA-F]+|\d+\.\d*(?:[eE][-+]?\d+)?|"
        r"\.\d+(?:[eE][-+]?\d+)?|\d+(?:[eE][-+]?\d+)?)[fFuU]?", body)


def ints(text, name):
    return [int(token.rstrip("uU"), 0) for token in array_tokens(text, name)]


def floats(text, name):
    return [float(token.rstrip("fF")) for token in array_tokens(text, name)]


def languages(text):
    body = text[text.index("kLanguageNames[]"):]
    body = body[:body.index("nullptr")]
    return re.findall(r'"([^"]*)"', body)


class Writer:
    def __init__(self):
        self.data = bytearray()

    def u8(self, value):
        self.data += struct.pack("<B", value)

    def u16(self, value):
        self.data += struct.pack("<H", value)

    def u32(self, value):
        self.data += struct.pack("<I", value)

    def f32(self, value):
        self.data += struct.pack("<f", value)

    def bytes(self, value):
        self.data += value


def build(params, task):
    names = languages(task)
    if len(names) != 109:
        raise SystemExit("expected 109 languages, got %d" % len(names))

    rows = ints(params, "kEmbeddingsNumRows")
    cols = ints(params, "kEmbeddingsNumCols")
    dims = ints(params, "kEmbeddingDimValues")
    features = ints(params, "kEmbeddingNumFeaturesValues")
    domains = ints(params, "kEmbeddingFeaturesDomainSizeValues")
    offsets = ints(params, "kConcatOffsetValues")
    if not (len(rows) == len(cols) == len(dims) == len(features) == len(domains) == len(offsets) == 6):
        raise SystemExit("embedding metadata is not six matrices")

    hidden_rows = ints(params, "kHiddenNumRows")[0]
    hidden_cols = ints(params, "kHiddenNumCols")[0]
    hidden_bias = ints(params, "kHiddenBiasNumRows")[0]
    softmax_rows = ints(params, "kSoftmaxNumRows")[0]
    softmax_cols = ints(params, "kSoftmaxNumCols")[0]
    softmax_bias = ints(params, "kSoftmaxBiasNumRows")[0]

    out = Writer()
    out.bytes(b"CLD3")
    out.u32(1)  # format version
    out.u32(len(names))
    for language in names:
        encoded = language.encode("utf-8")
        out.u16(len(encoded))
        out.bytes(encoded)

    out.u32(6)
    for index in range(6):
        weights = ints(params, "kEmbeddingsWeights%d" % index)
        scales = ints(params, "kEmbeddingsQuantScales%d" % index)
        if len(weights) != rows[index] * cols[index] or len(scales) != rows[index]:
            raise SystemExit("embedding %d size mismatch" % index)
        out.u32(rows[index])
        out.u32(cols[index])
        out.u32(features[index])
        out.u32(dims[index])
        out.u32(domains[index])
        out.u32(offsets[index])
        out.u32(1)  # QuantizationType.UINT8
        out.u32(len(scales))
        out.bytes(bytes(weights))
        for scale in scales:
            out.u16(scale)

    hidden = floats(params, "kHiddenWeights0")
    hidden_bias_values = floats(params, "kHiddenBiasWeights0")
    softmax = floats(params, "kSoftmaxWeights0")
    softmax_bias_values = floats(params, "kSoftmaxBiasWeights0")
    if len(hidden) != hidden_rows * hidden_cols:
        raise SystemExit("hidden layer size mismatch")
    if len(hidden_bias_values) != hidden_bias:
        raise SystemExit("hidden bias size mismatch")
    if len(softmax) != softmax_rows * softmax_cols:
        raise SystemExit("softmax size mismatch")
    if len(softmax_bias_values) != softmax_bias:
        raise SystemExit("softmax bias size mismatch")

    out.u32(hidden_rows)
    out.u32(hidden_cols)
    for value in hidden:
        out.f32(value)
    out.u32(hidden_bias)
    for value in hidden_bias_values:
        out.f32(value)
    out.u32(softmax_rows)
    out.u32(softmax_cols)
    for value in softmax:
        out.f32(value)
    out.u32(softmax_bias)
    for value in softmax_bias_values:
        out.f32(value)
    return bytes(out.data)


FILES = [
    "src/lang_id_nn_params.cc",
    "src/lang_id_nn_params.h",
    "src/task_context_params.cc",
    "src/task_context_params.h",
]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--upstream", required=True, type=Path,
                        help="google/cld3 checkout at the pinned commit")
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--hashes", action="store_true",
                        help="print SHA-256 of the source files read")
    args = parser.parse_args()

    params = read(args.upstream / "src/lang_id_nn_params.cc")
    task = read(args.upstream / "src/task_context_params.cc")
    data = build(params, task)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_bytes(data)
    print("wrote %s: %d bytes, sha256 %s" %
          (args.out, len(data), hashlib.sha256(data).hexdigest()))
    if args.hashes:
        for relative in FILES:
            digest = hashlib.sha256((args.upstream / relative).read_bytes()).hexdigest()
            print("%s  %s" % (digest, relative))
    return 0


if __name__ == "__main__":
    sys.exit(main())
