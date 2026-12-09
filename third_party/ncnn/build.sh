#!/usr/bin/env bash
# Builds Quesel's patched libncnn.so from the official ncnn 20261020 source release.
#
# Inputs are the release's full-source zip and the patch series in this directory. The output
# is one stripped shared library per ABI at <out>/<abi>/libncnn.so, which the Android build
# packs into the APK. The build is reproducible: the same zip, patches and toolchain produce
# the same bytes in a different working directory (SOURCE_DATE_EPOCH, path prefix maps and
# SHA-1 build IDs keep timestamps, absolute paths and random IDs out of the library).
#
# Only the CPU build is made (NCNN_VULKAN=OFF): Quesel's OCR models run on the CPU. The
# compiler flags and CMake options are ported unchanged from the build that measured these patches, so the
# resulting libraries stay byte-identical to the verified ones.
#
# Usage:
#   build.sh --zip <full-source.zip> --patches <dir> --ndk <dir> --out <dir> --abis <csv>
#            [--allow-toolchain-mismatch]
#
# --allow-toolchain-mismatch turns the pinned NDK and CMake version checks into warnings. It
# does not relax the zip or patch hashes: those always have to match.
set -euo pipefail

EXPECTED_ZIP_SHA256="699d9acc67489eee0993a551ca1ebc247bbf0f4e33babe1dec810e6a9a52b988"
EXPECTED_NDK_REV="30.0.16248370"
EXPECTED_CMAKE_VER="4.5.1"
EXPECTED_EPOCH="1792454400"

# The patch series is pinned by name and content. A patch that differs in one byte is refused.
declare -A PATCH_SHA256=(
  ["0001-ncnn-add-QueselLatV1-marker-fused-LAT-epilogue-7-8-a.patch"]="42beb3368d5dc4b84c352e842423ba3a52d7efa388eebed5b67ffb67a7675c9e"
  ["0002-arm82-avoid-latching-a53-a55-kernel-on-big.LITTLE-de.patch"]="cc5922de4bbe8ac5481ab57f24070134465adaedb8484bc05120821e8c5e9ada"
  ["0003-tests-add-and-extend-coverage-for-LAT-activation_typ.patch"]="507a546531d110fc6a2e6b26ce1447ce3b228ac5ed1bf4ca48035d2171faa195"
)

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SOURCE_ZIP=""
PATCH_DIR="$SCRIPT_DIR/patches"
NDK_DIR="${ANDROID_NDK_HOME:-}"
OUT_DIR=""
ABIS_CSV="arm64-v8a,x86_64"
ALLOW_MISMATCH=0

fail() { echo "ERROR: $*" >&2; exit 1; }

usage() {
  cat >&2 <<'EOF'
Usage: build.sh --zip <full-source.zip> --patches <dir> --ndk <dir> --out <dir> --abis <csv>
                [--allow-toolchain-mismatch]
EOF
  exit 2
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --zip) SOURCE_ZIP="$2"; shift 2 ;;
    --patches) PATCH_DIR="$2"; shift 2 ;;
    --ndk) NDK_DIR="$2"; shift 2 ;;
    --out) OUT_DIR="$2"; shift 2 ;;
    --abis) ABIS_CSV="$2"; shift 2 ;;
    --allow-toolchain-mismatch) ALLOW_MISMATCH=1; shift ;;
    -h|--help) usage ;;
    *) fail "unknown argument: $1 (try --help)" ;;
  esac
done

[[ -n "$SOURCE_ZIP" ]] || fail "--zip is required"
[[ -n "$OUT_DIR" ]] || fail "--out is required"
[[ -n "$NDK_DIR" ]] || fail "--ndk is required (or set ANDROID_NDK_HOME)"
[[ -n "$ABIS_CSV" ]] || fail "--abis is required"

for tool in unzip patch sha256sum cmake ninja nproc awk; do
  command -v "$tool" >/dev/null 2>&1 || fail "required tool not found in PATH: $tool"
done

# ---- checks: inputs, patches and toolchain ------------------------------------------------

[[ -f "$SOURCE_ZIP" ]] || fail "source zip not found: $SOURCE_ZIP"
zip_sha="$(sha256sum "$SOURCE_ZIP" | awk '{print $1}')"
[[ "$zip_sha" == "$EXPECTED_ZIP_SHA256" ]] ||
  fail "source zip SHA-256 mismatch: got $zip_sha, expected $EXPECTED_ZIP_SHA256"

[[ -d "$PATCH_DIR" ]] || fail "patch directory not found: $PATCH_DIR"
shopt -s nullglob
patch_files=("$PATCH_DIR"/*.patch)
shopt -u nullglob
[[ ${#patch_files[@]} -eq ${#PATCH_SHA256[@]} ]] ||
  fail "expected ${#PATCH_SHA256[@]} patches in $PATCH_DIR, found ${#patch_files[@]}"
for p in "${patch_files[@]}"; do
  name="$(basename "$p")"
  want="${PATCH_SHA256[$name]:-}"
  [[ -n "$want" ]] || fail "unexpected patch: $name"
  got="$(sha256sum "$p" | awk '{print $1}')"
  [[ "$got" == "$want" ]] || fail "patch SHA-256 mismatch for $name: got $got, expected $want"
done

[[ -f "$NDK_DIR/source.properties" ]] || fail "Android NDK not found at $NDK_DIR"
ndk_rev="$(awk -F'= *' '/^Pkg\.Revision/{print $2}' "$NDK_DIR/source.properties" | tr -d '[:space:]')"
cmake_ver="$(cmake --version | awk 'NR==1{print $3}')"
if [[ "$ndk_rev" != "$EXPECTED_NDK_REV" ]]; then
  [[ "$ALLOW_MISMATCH" -eq 1 ]] ||
    fail "NDK revision $ndk_rev != pinned $EXPECTED_NDK_REV (use --allow-toolchain-mismatch to override)"
  echo "WARN: NDK revision $ndk_rev != pinned $EXPECTED_NDK_REV" >&2
fi
if [[ "$cmake_ver" != "$EXPECTED_CMAKE_VER" ]]; then
  [[ "$ALLOW_MISMATCH" -eq 1 ]] ||
    fail "CMake version $cmake_ver != pinned $EXPECTED_CMAKE_VER (use --allow-toolchain-mismatch to override)"
  echo "WARN: CMake version $cmake_ver != pinned $EXPECTED_CMAKE_VER" >&2
fi

echo "ncnn 20261020 source build"
echo "  zip:     $SOURCE_ZIP ($zip_sha)"
echo "  patches: $PATCH_DIR"
for p in "${patch_files[@]}"; do echo "    $(basename "$p")"; done
echo "  NDK:     $NDK_DIR (Pkg.Revision=$ndk_rev)"
echo "  CMake:   $cmake_ver"
echo "  ABIs:    $ABIS_CSV"

# ---- extract a fresh tree and apply the patch series in order ------------------------------

WORK="$(mktemp -d "${TMPDIR:-/tmp}/quesel-ncnn.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/src"
unzip -q "$SOURCE_ZIP" -d "$WORK/src"
src="$WORK/src"
# The release zip unpacks its tree at the root; accept a single wrapper directory too.
if [[ ! -f "$src/CMakeLists.txt" ]]; then
  tops=()
  for d in "$src"/*/; do [[ -d "$d" ]] && tops+=("$d"); done
  [[ ${#tops[@]} -eq 1 && -f "${tops[0]}CMakeLists.txt" ]] ||
    fail "source zip has no top-level CMakeLists.txt"
  src="${tops[0]%/}"
fi
for p in "${patch_files[@]}"; do
  echo "applying $(basename "$p")"
  patch -d "$src" -p1 --fuzz=0 -s < "$p" || fail "patch failed: $(basename "$p")"
done

# ---- layers --------------------------------------------------------------------------------
# Only the layers Quesel's OCR networks use (every .param in models.json and assets/ncnn-lat),
# plus those ncnn creates internally for them (packing, casts, padding, fused activations, the
# Gemm/Softmax inside attention and deconvolution). The rest is left out (1.7 MB less for arm64).
# A network with another layer fails to load: add its layer here together with it.
KEEP_LAYERS="BinaryOp Convolution ConvolutionDepthWise HardSwish Split Swish Reshape Gemm LayerNorm
  Pooling HardSigmoid Permute GELU MultiHeadAttention Input Concat Squeeze Softmax Interp Reduction
  Deconvolution Sigmoid Padding ExpandDims BatchNorm Packing Cast Crop Flatten InnerProduct Clip ReLU
  Mish Bias Scale Dequantize Quantize Requantize Noop MemoryData Eltwise UnaryOp QueselLatV1"
layer_flags=()
while read -r layer; do
  [[ " $(echo $KEEP_LAYERS) " == *" $layer "* ]] || layer_flags+=("-DWITH_LAYER_${layer,,}=OFF")
done < <(grep -oE 'ncnn_add_layer\([A-Za-z0-9_]+' "$src/src/CMakeLists.txt" | sed 's/ncnn_add_layer(//')
echo "ncnn layers left out: ${#layer_flags[@]}"

# ---- build -------------------------------------------------------------------------------

export SOURCE_DATE_EPOCH="$EXPECTED_EPOCH"
export ZERO_AR_DATE=1
jobs="$(nproc)"
common_flags="-ffile-prefix-map=${WORK}=/quesel-work -fdebug-prefix-map=${WORK}=/quesel-work -fmacro-prefix-map=${WORK}=/quesel-work"
ld_flags="-Wl,--build-id=sha1"
started=$SECONDS

IFS=',' read -ra ABIS <<< "$ABIS_CSV"
for abi in "${ABIS[@]}"; do
  bdir="$WORK/build_$abi"
  idir="$OUT_DIR/$abi"
  rm -rf "$bdir" "$idir"
  mkdir -p "$idir"

  cmake -S "$src" -B "$bdir" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK_DIR/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" \
    -DANDROID_PLATFORM=android-30 \
    -DANDROID_USE_LEGACY_TOOLCHAIN_FILE=False \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_INSTALL_PREFIX="$idir" \
    -DNCNN_VERSION=20261020 \
    -DNCNN_VERSION_STRING=1.0.20261020 \
    -DNCNN_VULKAN=OFF \
    -DNCNN_SHARED_LIB=ON \
    -DNCNN_C_API=ON \
    -DNCNN_BUILD_TOOLS=OFF \
    -DNCNN_BUILD_EXAMPLES=OFF \
    -DNCNN_BUILD_BENCHMARK=OFF \
    -DNCNN_BUILD_TESTS=OFF \
    -DNCNN_PYTHON=OFF \
    -DNCNN_INT8=OFF \
    -DNCNN_PIXEL_ROTATE=OFF \
    -DNCNN_PIXEL_AFFINE=OFF \
    -DNCNN_PIXEL_DRAWING=OFF \
    "${layer_flags[@]}" \
    -DCMAKE_C_FLAGS="$common_flags" \
    -DCMAKE_CXX_FLAGS="$common_flags" \
    -DCMAKE_SHARED_LINKER_FLAGS="$ld_flags" \
    >/dev/null
  cmake --build "$bdir" -j"$jobs" >/dev/null
  cmake --build "$bdir" --target install/strip -j"$jobs" >/dev/null

  so="$idir/lib/libncnn.so"
  [[ -f "$so" ]] || fail "install/strip did not produce $so"
  mv "$so" "$idir/libncnn.so"
  find "$idir" -mindepth 1 -maxdepth 1 ! -name libncnn.so -exec rm -rf {} +
  echo "built $abi in $((SECONDS - started)) s"
done

echo "ncnn build finished in $((SECONDS - started)) s"
for abi in "${ABIS[@]}"; do
  so="$OUT_DIR/$abi/libncnn.so"
  [[ -f "$so" ]] || fail "missing output: $so"
  echo "  $abi $(sha256sum "$so" | awk '{print $1}')"
done
