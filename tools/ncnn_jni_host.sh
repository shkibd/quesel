#!/usr/bin/env bash
# Builds the ncnn JNI shim for the desktop core tests (Linux/macOS) next to the vision fixtures.
#
#   tools/ncnn_jni_host.sh [fixture-dir]
#
# The fixture directory must already contain the stock Linux libncnn.so from
# tools/fetch_vision_fixtures.sh; the shim opens it by its absolute path at run time, so the
# Ubuntu library's SONAME (libncnn.so.1) and its file name do not have to agree. The tests skip
# (Assume) when the shim or libncnn.so is missing.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${1:-$ROOT/core/fixtures/vision}"
SRC="$ROOT/third_party/ncnn/jni/quesel_ncnn_jni.cpp"
NCNN="$OUT/libncnn.so"

if [ ! -f "$NCNN" ]; then
  echo "missing $NCNN: run tools/fetch_vision_fixtures.sh first" >&2
  exit 1
fi
if [ ! -f "$SRC" ]; then
  echo "missing $SRC" >&2
  exit 1
fi

JAVAC="$(readlink -f "$(command -v javac)")"
JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$JAVAC")")}"
if [ ! -f "$JAVA_HOME/include/jni.h" ]; then
  echo "jni.h not found under $JAVA_HOME/include (set JAVA_HOME)" >&2
  exit 1
fi
JNI_INCLUDES=(-I"$JAVA_HOME/include" -I"$ROOT/tools/jni")
case "$(uname -s)" in
  Linux) JNI_INCLUDES+=(-I"$JAVA_HOME/include/linux") ;;
  Darwin) JNI_INCLUDES+=(-I"$JAVA_HOME/include/darwin") ;;
esac

CXX="${CXX:-c++}"
"$CXX" -std=c++17 -O2 -fPIC -shared -fvisibility=hidden "${JNI_INCLUDES[@]}" \
  -o "$OUT/libquesel_ncnn.so" \
  "$ROOT/third_party/ncnn/jni/quesel_ncnn_jni.cpp" "$ROOT/third_party/ncnn/jni/quesel_ncnn_api.cpp"
echo "built $OUT/libquesel_ncnn.so"
