#!/usr/bin/env bash
# Cross-compile bergamot-translator + the C API for Android.
#
#   ./build-android.sh                 # arm64-v8a and x86_64
#   ./build-android.sh arm64-v8a
#
# The Gradle build runs this script (app/bergamot.gradle.kts) with BERGAMOT_SRC, BERGAMOT_WORK and
# BERGAMOT_LIB_OUT pointing into app/build, and BERGAMOT_CLI=0 to skip the measuring tool.
#
# NDK r30 is expected in ~/Android/Sdk/ndk/android-ndk-r30 (override with
# ANDROID_NDK_ROOT).  Outputs: app/bergamot/<abi>/libbergamot.so (packed into the APK) and
# build/out/<abi>/bt-cli (a command-line tool for measuring on a phone over adb).
# ruy picks its dot-product kernels at run time, so the generic ARMv8.0 build is also the
# fastest one on newer phones.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC="${BERGAMOT_SRC:-$ROOT/build/bergamot-src}"
WORK="${BERGAMOT_WORK:-$ROOT/build}"
LIB_OUT="${BERGAMOT_LIB_OUT:-$ROOT/../../app/bergamot}"
CLI="${BERGAMOT_CLI:-1}"
COMMIT="9271618ebbdc5d21ac4dc4df9e72beb7ce644774"
NDK="${ANDROID_NDK_ROOT:-$HOME/Android/Sdk/ndk/android-ndk-r30}"
TOOLCHAIN="$NDK/build/cmake/android.toolchain.cmake"
STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
PLATFORM="${ANDROID_PLATFORM:-android-30}"

if [ ! -f "$TOOLCHAIN" ]; then
  echo "Android NDK not found at $NDK (set ANDROID_NDK_ROOT)" >&2
  exit 1
fi

if [ ! -d "$SRC/.git" ]; then
  git clone https://github.com/browsermt/bergamot-translator "$SRC"
fi
git -C "$SRC" fetch --depth 1 origin "$COMMIT" 2>/dev/null || true
git -C "$SRC" checkout -q "$COMMIT"
git -C "$SRC" submodule update --init --recursive --depth 1
BERGAMOT_SRC="$SRC" python3 "$ROOT/scripts/patch-bergamot.py"

build_tree() {
  local abi="$1" arch="$2" tag="$3"
  local bdir="$WORK/android-$tag"
  echo "=== $abi (BUILD_ARCH=$arch) -> $bdir"
  cmake -S "$SRC" -B "$bdir" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
    -DANDROID_ABI="$abi" \
    -DANDROID_PLATFORM="$PLATFORM" \
    -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release \
    -DCOMPILE_TESTS=OFF \
    -DCOMPILE_PYTHON=OFF \
    -DGIT_SUBMODULE=OFF \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DBUILD_ARCH="$arch" \
    -DUSE_RUY=ON \
    -DUSE_RUY_SGEMM=ON \
    -DSSPLIT_USE_INTERNAL_PCRE2=ON \
    -DBT_API_DIR="$ROOT/api"
  if [ "$CLI" = 1 ]; then ninja -C "$bdir" -j"$(nproc)" btapi bt-cli; else ninja -C "$bdir" -j"$(nproc)" btapi; fi
}

install_lib() {
  local bdir="$1" abi="$2"
  local lib="$LIB_OUT/$abi" cli="$WORK/out/$abi"
  mkdir -p "$lib"
  cp "$bdir/bt-api/libbergamot.so" "$lib/libbergamot.so"
  "$STRIP" --strip-unneeded "$lib/libbergamot.so"
  if [ "$CLI" = 1 ]; then
    mkdir -p "$cli"
    cp "$bdir/bt-api/bt-cli" "$cli/bt-cli"
    "$STRIP" --strip-unneeded "$cli/bt-cli"
  fi
  echo "built $lib/libbergamot.so ($(stat -c%s "$lib/libbergamot.so") bytes)"
}

if [ $# -gt 0 ]; then
  ABIS=("$@")
else
  ABIS=(arm64-v8a x86_64)
fi

for abi in "${ABIS[@]}"; do
  case "$abi" in
    arm64-v8a) build_tree arm64-v8a armv8-a arm64; install_lib "$WORK/android-arm64" arm64-v8a ;;
    x86_64) build_tree x86_64 x86-64-v2 x86_64; install_lib "$WORK/android-x86_64" x86_64 ;;
    *) echo "unsupported ABI: $abi" >&2; exit 2 ;;
  esac
done
