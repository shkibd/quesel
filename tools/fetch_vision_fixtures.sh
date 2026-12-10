#!/bin/sh
# Fetches the desktop fixtures for the object-selection tests:
#   - the PP-PicoDet 320 ncnn conversion (BSD-3-Clause conversion, Apache-2.0 weights)
#   - a Linux x86_64 libncnn.so so core tests can run the real network on the desktop
# The two screenshots and manifest.txt are committed. Pinned URLs; no network at test time.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT/core/fixtures/vision"
mkdir -p .
Q=https://raw.githubusercontent.com/Qengineering/PP-PicoDet-ncnn-Raspberry-Pi-4/e778b08a49dac7bbc8db24330f1c0ebafa452e83
curl -fsSL -o picodet.param "$Q/picodet_s_320_coco_lcnet-opt.param"
curl -fsSL -o picodet.bin "$Q/picodet_s_320_coco_lcnet-opt.bin"
if [ ! -f libncnn.so ]; then
  tmp=$(mktemp -d)
  curl -fsSL -o "$tmp/ncnn.zip" https://github.com/Tencent/ncnn/releases/download/20261020/ncnn-20261020-ubuntu-2204-shared.zip
  unzip -q -o "$tmp/ncnn.zip" -d "$tmp"
  cp "$tmp"/ncnn-20261020-ubuntu-2204-shared/lib/libncnn.so.1.0.20261020 libncnn.so
  chmod +x libncnn.so
  rm -rf "$tmp"
fi
sha256sum -c <<'SUMS'
a8dc8836acbacb1258c9a391675326186cface6dde95ba6f916f8014af645963  picodet.bin
bd1c2a5ea3b6e6cbf6eecacb5dd074965367798e804b87a79b0a0d2c92f6535a  picodet.param
751c4e8a00bfe2cc61787263a28bfa6baeb17a9f41d14708c3fc2af18d54f558  libncnn.so
SUMS
# The core tests load ncnn through Quesel's JNI shim; build it next to the library.
"$ROOT/tools/ncnn_jni_host.sh" "$ROOT/core/fixtures/vision"
