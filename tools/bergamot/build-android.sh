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
#
# Reproducible (SOURCE_DATE_EPOCH, prefix maps, SHA-1 build IDs), 16 KB pages, section GC/ICF.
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
READELF="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
PLATFORM="${ANDROID_PLATFORM:-android-30}"

# Same epoch as the ncnn build: no wall-clock time may reach the library.
export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-1792454400}" ZERO_AR_DATE=1
common_flags="-ffile-prefix-map=$WORK=/quesel-bergamot -fdebug-prefix-map=$WORK=/quesel-bergamot -fmacro-prefix-map=$WORK=/quesel-bergamot"
common_flags="$common_flags -ffile-prefix-map=$ROOT=/quesel-bergamot-tools -fdebug-prefix-map=$ROOT=/quesel-bergamot-tools -fmacro-prefix-map=$ROOT=/quesel-bergamot-tools -ffunction-sections -fdata-sections -fvisibility=hidden"
cxx_flags="$common_flags -fvisibility-inlines-hidden"
# -S strips debug at link: the build ID hashes the output, and PCRE2's nested build would
# otherwise put its work-directory paths in it (different dirs, different bytes).
ld_flags="-Wl,--build-id=sha1 -Wl,--gc-sections -Wl,--icf=safe -Wl,-S"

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
# Submodules are pinned by COMMIT: refuse a moved HEAD, a missing submodule or another commit.
[ "$(git -C "$SRC" rev-parse HEAD)" = "$COMMIT" ] || { echo "bergamot source is not at $COMMIT" >&2; exit 1; }
! git -C "$SRC" submodule status --recursive | grep '^[^ ]' >&2 || { echo "bergamot submodules differ from $COMMIT" >&2; exit 1; }
BERGAMOT_SRC="$SRC" python3 "$ROOT/scripts/patch-bergamot.py"

build_tree() {
  local abi="$1" arch="$2" tag="$3"
  local bdir="$WORK/android-$tag"
  echo "=== $abi (BUILD_ARCH=$arch) -> $bdir"
  local args=(
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN"
    -DANDROID_ABI="$abi"
    -DANDROID_PLATFORM="$PLATFORM"
    -DANDROID_STL=c++_static
    -DANDROID_USE_LEGACY_TOOLCHAIN_FILE=False
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON
    -DCMAKE_BUILD_TYPE=Release
    -DCMAKE_C_FLAGS="$common_flags"
    -DCMAKE_CXX_FLAGS="$cxx_flags"
    -DCMAKE_SHARED_LINKER_FLAGS="$ld_flags"
    -DCMAKE_EXE_LINKER_FLAGS="$ld_flags"
    -DCOMPILE_TESTS=OFF
    -DCOMPILE_PYTHON=OFF
    -DGIT_SUBMODULE=OFF
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5
    -DBUILD_ARCH="$arch"
    -DUSE_RUY=ON
    -DUSE_RUY_SGEMM=ON
    -DSSPLIT_USE_INTERNAL_PCRE2=ON
    -DBT_API_DIR="$ROOT/api" -DCMAKE_PROJECT_INCLUDE="$ROOT/../jni/neutral-paths.cmake")
  # A tree configured with other options keeps stale toolchain settings in its cache (a changed
  # toolchain mode compiled arm64 code for x86): such a tree starts fresh.
  local stamp; stamp=$(printf '%s\n' "${args[@]}" | sha256sum)
  [ "$(cat "$bdir/.quesel-config" 2>/dev/null)" = "$stamp" ] || rm -rf "$bdir"
  cmake -S "$SRC" -B "$bdir" -G Ninja "${args[@]}"
  echo "$stamp" > "$bdir/.quesel-config"
  if [ "$CLI" = 1 ]; then ninja -C "$bdir" -j"$(nproc)" btapi bt-cli; else ninja -C "$bdir" -j"$(nproc)" btapi; fi
}

install_lib() {
  local bdir="$1" abi="$2"
  local lib="$LIB_OUT/$abi" cli="$WORK/out/$abi"
  mkdir -p "$lib"
  cp "$bdir/bt-api/libbergamot.so" "$lib/libbergamot.so"
  "$STRIP" --strip-unneeded "$lib/libbergamot.so"
  "$ROOT/../../tools/check_android_so.sh" "$READELF" "$lib/libbergamot.so"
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
