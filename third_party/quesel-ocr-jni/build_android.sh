#!/usr/bin/env bash
# Builds libquesel_ocr.so for Android from pinned dependency sources.
#
# Inputs (downloaded and SHA-256 verified by app/quesel-ocr.gradle.kts):
#   --sources <dir>       opencv-mobile-4.14.0.zip, leptonica-1.87.0.tar.gz,
#                         tesseract-5.5.1.tar.gz
#   --ncnn-zip <file>     ncnn-20261020-full-source.zip (same zip as buildNcnn)
#   --ncnn-lib <dir>      buildNcnn output directory with <abi>/libncnn.so
#   --ncnn-patches <dir>  third_party/ncnn/patches (for the matching ncnn headers)
#   --ndk <dir>           Android NDK matching buildNcnn's pinned revision
#   --out <dir>           output directory; writes <abi>/libquesel_ocr.so
#   --work <dir>          build work directory
#   --abis <csv>
#
# Only the CPU build of ncnn is used (the one buildNcnn makes). The final library links
# libncnn.so and is deliberately NOT linked with -fopenmp/-static-openmp: every OpenMP
# symbol stays undefined in libquesel_ocr.so and binds to the one OpenMP runtime inside
# libncnn.so at load time.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
SOURCE_DIR=""
NCNN_ZIP=""
NCNN_LIB_DIR=""
NCNN_PATCHES=""
NDK_DIR=""
OUT_DIR=""
WORK_DIR=""
ABIS_CSV="arm64-v8a,x86_64"

fail() { echo "ERROR: $*" >&2; exit 1; }
usage() {
    cat >&2 <<'EOF'
Usage: build_android.sh --sources D --ncnn-zip F --ncnn-lib D --ncnn-patches D \
                        --ndk D --out D --work D [--abis arm64-v8a,x86_64]
EOF
    exit 2
}
while [[ $# -gt 0 ]]; do
    case "$1" in
        --sources) SOURCE_DIR="$2"; shift 2 ;;
        --ncnn-zip) NCNN_ZIP="$2"; shift 2 ;;
        --ncnn-lib) NCNN_LIB_DIR="$2"; shift 2 ;;
        --ncnn-patches) NCNN_PATCHES="$2"; shift 2 ;;
        --ndk) NDK_DIR="$2"; shift 2 ;;
        --out) OUT_DIR="$2"; shift 2 ;;
        --work) WORK_DIR="$2"; shift 2 ;;
        --abis) ABIS_CSV="$2"; shift 2 ;;
        -h|--help) usage ;;
        *) fail "unknown argument: $1" ;;
    esac
done
for v in SOURCE_DIR NCNN_ZIP NCNN_LIB_DIR NCNN_PATCHES NDK_DIR OUT_DIR WORK_DIR; do
    [[ -n "${!v}" ]] || fail "--${v,,} is required"
done
for tool in unzip tar patch cmake ninja nproc awk realpath; do
    command -v "$tool" >/dev/null 2>&1 || fail "required tool not found: $tool"
done
SOURCE_DIR="$(realpath -m "$SOURCE_DIR")"
NCNN_ZIP="$(realpath -m "$NCNN_ZIP")"
NCNN_LIB_DIR="$(realpath -m "$NCNN_LIB_DIR")"
NCNN_PATCHES="$(realpath -m "$NCNN_PATCHES")"
NDK_DIR="$(realpath -m "$NDK_DIR")"
OUT_DIR="$(realpath -m "$OUT_DIR")"
WORK_DIR="$(realpath -m "$WORK_DIR")"
[[ -d "$NDK_DIR/toolchains/llvm/prebuilt" ]] || fail "NDK not found at $NDK_DIR"
BIN="$(ls -d "$NDK_DIR"/toolchains/llvm/prebuilt/*/bin | head -1)"
JOBS="$(nproc)"

mkdir -p "$WORK_DIR/src" "$OUT_DIR"
for f in "$SOURCE_DIR/opencv-mobile-4.14.0.zip" "$SOURCE_DIR/leptonica-1.87.0.tar.gz" \
         "$SOURCE_DIR/tesseract-5.5.1.tar.gz" "$NCNN_ZIP"; do
    [[ -f "$f" ]] || fail "missing source archive: $f"
done

# ---- extract sources once ----------------------------------------------------------------
rm -rf "$WORK_DIR/src"
mkdir -p "$WORK_DIR/src"
unzip -q "$SOURCE_DIR/opencv-mobile-4.14.0.zip" -d "$WORK_DIR/src"
tar xzf "$SOURCE_DIR/leptonica-1.87.0.tar.gz" -C "$WORK_DIR/src"
tar xzf "$SOURCE_DIR/tesseract-5.5.1.tar.gz" -C "$WORK_DIR/src"
OCV_SRC="$WORK_DIR/src/opencv-mobile-4.14.0"
LEPT_SRC="$WORK_DIR/src/leptonica-1.87.0"
TESS_SRC="$WORK_DIR/src/tesseract-5.5.1"
for d in "$OCV_SRC" "$LEPT_SRC" "$TESS_SRC"; do [[ -d "$d" ]] || fail "bad source archive layout: $d missing"; done

# ncnn headers: extract, apply the same patches as buildNcnn, configure per ABI to generate
# platform.h / ncnn_export.h / layer enum headers matching libncnn.so's build flags.
rm -rf "$WORK_DIR/ncnn-src" "$WORK_DIR/ncnn-raw"
mkdir -p "$WORK_DIR/ncnn-raw"
unzip -q "$NCNN_ZIP" -d "$WORK_DIR/ncnn-raw"
if [[ -f "$WORK_DIR/ncnn-raw/CMakeLists.txt" ]]; then
    mv "$WORK_DIR/ncnn-raw" "$WORK_DIR/ncnn-src"
else
    tops=("$WORK_DIR"/ncnn-raw/*/)
    [[ ${#tops[@]} -eq 1 && -f "${tops[0]}CMakeLists.txt" ]] || fail "ncnn zip has no root CMakeLists.txt"
    mv "${tops[0]%/}" "$WORK_DIR/ncnn-src"; rm -rf "$WORK_DIR/ncnn-raw"
fi
shopt -s nullglob
for p in "$NCNN_PATCHES"/*.patch; do
    patch -d "$WORK_DIR/ncnn-src" -p1 --fuzz=0 -s < "$p" || fail "ncnn patch failed: $(basename "$p")"
done
shopt -u nullglob

# opencv-mobile's own CMake options (build script release) with the overrides for this build.
mapfile -t OCV_OPTIONS < "$OCV_SRC/options.txt"

NEUTRAL_PATHS="$ROOT/tools/jni/neutral-paths.cmake"
common_cmake_flags=(
    -G Ninja
    -DCMAKE_PROJECT_INCLUDE="$NEUTRAL_PATHS"
    -DCMAKE_BUILD_TYPE=Release
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    -DCMAKE_C_FLAGS="-ffunction-sections -fdata-sections -fvisibility=hidden"
    -DCMAKE_CXX_FLAGS="-ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden"
)

toolchain_args() {  # $1 = abi
    local abi="$1"
    local target
    case "$abi" in
        arm64-v8a) target=aarch64-linux-android30 ;;
        x86_64) target=x86_64-linux-android30 ;;
        *) fail "unsupported ABI: $abi" ;;
    esac
    TOOLCHAIN_ARG=(-DCMAKE_TOOLCHAIN_FILE="$NDK_DIR/build/cmake/android.toolchain.cmake"
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-30
        -DANDROID_USE_LEGACY_TOOLCHAIN_FILE=False
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON
        -DCMAKE_FIND_ROOT_PATH_MODE_PACKAGE=BOTH)
    CLANG_TARGET="$target"
}

prepare_cpufeatures() {  # $1 = abi, $2 = output prefix
    local abi="$1" prefix="$2"
    toolchain_args "$abi"
    local compat="$prefix/cpufeatures"
    local src="$NDK_DIR/sources/android/cpufeatures"
    [[ -f "$src/cpu-features.c" ]] || fail "NDK cpu-features source missing at $src"
    rm -rf "$compat"
    mkdir -p "$compat/lib/cmake/CpuFeaturesNdkCompat" "$compat/include/ndk_compat"
    cp "$src/cpu-features.h" "$compat/include/ndk_compat/"
    "$BIN/$CLANG_TARGET-clang" -O2 -fPIC -c "$src/cpu-features.c" -I"$src" -o "$compat/cpu-features.o"
    "$BIN/llvm-ar" rcs "$compat/lib/libcpufeatures.a" "$compat/cpu-features.o"
    cat > "$compat/lib/cmake/CpuFeaturesNdkCompat/CpuFeaturesNdkCompatConfig.cmake" <<'EOF'
if(NOT TARGET CpuFeatures::ndk_compat)
  add_library(CpuFeatures::ndk_compat STATIC IMPORTED)
  set_target_properties(CpuFeatures::ndk_compat PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_LIST_DIR}/../../libcpufeatures.a"
    INTERFACE_INCLUDE_DIRECTORIES "${CMAKE_CURRENT_LIST_DIR}/../../../include/ndk_compat")
endif()
EOF
    CPUFEATURES_DIR="$compat/lib/cmake/CpuFeaturesNdkCompat"
}

IFS=',' read -ra ABIS <<< "$ABIS_CSV"
for abi in "${ABIS[@]}"; do
    toolchain_args "$abi"
    b="$WORK_DIR/$abi"
    mkdir -p "$b"
    echo "== $abi: opencv-mobile 4.14.0 (core, imgproc, highgui)"
    ocv_prefix="$b/ocv-prefix"
    cmake -S "$OCV_SRC" -B "$b/opencv" "${common_cmake_flags[@]}" "${TOOLCHAIN_ARG[@]}" \
        "${OCV_OPTIONS[@]}" \
        -DBUILD_LIST=core,imgproc,highgui \
        -DCMAKE_INSTALL_PREFIX="$ocv_prefix" \
        -DBUILD_SHARED_LIBS=OFF -DBUILD_JAVA=OFF -DWITH_OPENCL=OFF -DWITH_OPENCL_SVM=OFF \
        -DWITH_OPENMP=ON \
        -DOPENCV_SKIP_PYTHON_LOADER=ON \
        -DPARALLEL_ENABLE_PLUGINS=OFF -DVIDEOIO_ENABLE_PLUGINS=OFF -DHIGHGUI_ENABLE_PLUGINS=OFF \
        > "$b/opencv-cfg.log" 2>&1 || { tail -40 "$b/opencv-cfg.log" >&2; fail "opencv configure"; }
    # OpenCV compiles a report of its configuration in, with the paths of the tools.
    sed -i "s|$ROOT/|/build/quesel/|g; s|$HOME/|/build/|g" "$b/opencv/modules/core/version_string.inc"
    cmake --build "$b/opencv" -j "$JOBS" > "$b/opencv-build.log" 2>&1 ||
        { tail -40 "$b/opencv-build.log" >&2; fail "opencv build"; }
    cmake --install "$b/opencv" > "$b/opencv-install.log" 2>&1 || fail "opencv install"
    [[ -f "$ocv_prefix/sdk/native/jni/OpenCVConfig.cmake" ]] || fail "opencv config missing"

    echo "== $abi: leptonica 1.87.0 + tesseract 5.5.1"
    tess_prefix="$b/tess-prefix"
    prepare_cpufeatures "$abi" "$b"
    cmake -S "$LEPT_SRC" -B "$b/leptonica" "${common_cmake_flags[@]}" "${TOOLCHAIN_ARG[@]}" \
        -DCMAKE_INSTALL_PREFIX="$tess_prefix" \
        -DBUILD_SHARED_LIBS=OFF -DBUILD_PROG=OFF -DSW_BUILD=OFF \
        -DENABLE_ZLIB=OFF -DENABLE_PNG=OFF -DENABLE_GIF=OFF -DENABLE_JPEG=OFF \
        -DENABLE_TIFF=OFF -DENABLE_WEBP=OFF -DENABLE_OPENJPEG=OFF \
        > "$b/leptonica-cfg.log" 2>&1 || { tail -40 "$b/leptonica-cfg.log" >&2; fail "leptonica configure"; }
    cmake --build "$b/leptonica" -j "$JOBS" > "$b/leptonica-build.log" 2>&1 ||
        { tail -40 "$b/leptonica-build.log" >&2; fail "leptonica build"; }
    cmake --install "$b/leptonica" > "$b/leptonica-install.log" 2>&1 || fail "leptonica install"
    cmake -S "$TESS_SRC" -B "$b/tesseract" "${common_cmake_flags[@]}" "${TOOLCHAIN_ARG[@]}" \
        -DCMAKE_INSTALL_PREFIX="$tess_prefix" \
        -DCMAKE_CXX_FLAGS="-DTESSERACT_DISABLE_DEBUG_FONTS -DTESSERACT_IMAGEDATA_AS_PIX -ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden" \
        -DLeptonica_DIR="$tess_prefix/lib/cmake/leptonica" \
        -DCpuFeaturesNdkCompat_DIR="$CPUFEATURES_DIR" \
        -DBUILD_SHARED_LIBS=OFF -DBUILD_TRAINING_TOOLS=OFF -DBUILD_TESTS=OFF \
        -DGRAPHICS_DISABLED=ON -DDISABLED_LEGACY_ENGINE=ON -DDISABLE_ARCHIVE=ON \
        -DDISABLE_CURL=ON -DDISABLE_TIFF=ON -DOPENMP_BUILD=OFF -DSW_BUILD=OFF \
        -DENABLE_NATIVE=OFF -DINSTALL_CONFIGS=OFF -DENABLE_LTO=OFF -DLEPT_TIFF_RESULT=1 \
        > "$b/tesseract-cfg.log" 2>&1 || { tail -40 "$b/tesseract-cfg.log" >&2; fail "tesseract configure"; }
    cmake --build "$b/tesseract" -j "$JOBS" > "$b/tesseract-build.log" 2>&1 ||
        { tail -40 "$b/tesseract-build.log" >&2; fail "tesseract build"; }
    cmake --install "$b/tesseract" > "$b/tesseract-install.log" 2>&1 || fail "tesseract install"
    [[ -f "$tess_prefix/lib/libtesseract.a" && -f "$tess_prefix/lib/libleptonica.a" ]] ||
        fail "tesseract/leptonica archives missing"

    echo "== $abi: ncnn headers + Quesel OCR static library"
    rm -rf "$b/ncnn-include" "$b/ncnn-cmake"
    cmake -S "$WORK_DIR/ncnn-src" -B "$b/ncnn-headers" -G Ninja "${TOOLCHAIN_ARG[@]}" \
        -DCMAKE_BUILD_TYPE=Release -DNCNN_VERSION=20261020 -DNCNN_VERSION_STRING=1.0.20261020 \
        -DNCNN_VULKAN=OFF -DNCNN_SHARED_LIB=ON -DNCNN_C_API=ON -DNCNN_BUILD_TOOLS=OFF \
        -DNCNN_BUILD_EXAMPLES=OFF -DNCNN_BUILD_BENCHMARK=OFF -DNCNN_BUILD_TESTS=OFF \
        -DNCNN_PYTHON=OFF -DNCNN_INT8=OFF -DNCNN_PIXEL=OFF -DNCNN_PIXEL_ROTATE=OFF \
        -DNCNN_PIXEL_AFFINE=OFF -DNCNN_PIXEL_DRAWING=OFF \
        > "$b/ncnn-headers-cfg.log" 2>&1 || { tail -40 "$b/ncnn-headers-cfg.log" >&2; fail "ncnn header configure"; }
    mkdir -p "$b/ncnn-include"
    cp "$WORK_DIR/ncnn-src"/src/*.h "$b/ncnn-include/"
    cp "$b/ncnn-headers"/src/*.h "$b/ncnn-include/"
    mkdir -p "$b/ncnn-cmake"
    cat > "$b/ncnn-cmake/ncnnConfig.cmake" <<EOF
set(ncnn_FOUND TRUE)
if(NOT TARGET ncnn)
  add_library(ncnn SHARED IMPORTED)
  set_target_properties(ncnn PROPERTIES
    IMPORTED_LOCATION "$NCNN_LIB_DIR/$abi/libncnn.so"
    INTERFACE_INCLUDE_DIRECTORIES "$b/ncnn-include")
endif()
EOF

    # Quesel's libncnn.so is built without RTTI (ncnn's default), so it exports no typeinfo; the
    # engine derives from ncnn::UnlockedPoolAllocator and would reference its typeinfo. The engine
    # uses no dynamic_cast or typeid, so it is built without RTTI too.
    cmake -S "$ROOT/third_party/quesel-ocr" -B "$b/engine" -G Ninja "${TOOLCHAIN_ARG[@]}" \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_CXX_FLAGS="-ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden -fno-rtti" \
        -DQUESEL_OCR_ANDROID=ON -DQUESEL_OCR_TESS=ON -DQUESEL_OCR_TESS_ROOT="$tess_prefix" \
        -DQUESEL_OCR_MNN=OFF -DQUESEL_OCR_OCV_ROOT="$ocv_prefix/sdk/native" \
        -Dncnn_DIR="$b/ncnn-cmake" -DCMAKE_PROJECT_INCLUDE="$NEUTRAL_PATHS" \
        > "$b/engine-cfg.log" 2>&1 || { tail -60 "$b/engine-cfg.log" >&2; fail "Quesel OCR configure"; }
    cmake --build "$b/engine" --target quesel_ocr -j "$JOBS" > "$b/engine-build.log" 2>&1 ||
        { tail -60 "$b/engine-build.log" >&2; fail "Quesel OCR build"; }
    [[ -f "$b/engine/libquesel_ocr.a" ]] || fail "libquesel_ocr.a missing"

    echo "== $abi: link libquesel_ocr.so (no -fopenmp at link: OpenMP resolves from libncnn.so)"
    # libncnn.so links libc++ statically and exports it. Named before libncnn.so, the static
    # libc++ resolves every C++ runtime symbol inside this library: half of one copy and half of
    # the other broke exceptions (a caught OpenCV exception ended in std::terminate on the phone).
    case "$abi" in arm64-v8a) triple=aarch64-linux-android ;; x86_64) triple=x86_64-linux-android ;; esac
    sysroot_lib="$(dirname "$BIN")/sysroot/usr/lib/$triple"
    static_libs=("$b/engine/libquesel_ocr.a" "$tess_prefix/lib/libtesseract.a" "$tess_prefix/lib/libleptonica.a")
    while IFS= read -r -d '' f; do static_libs+=("$f"); done < <(
        find "$ocv_prefix/sdk/native/staticlibs/$abi" "$ocv_prefix/sdk/native/3rdparty/libs/$abi" \
            -name '*.a' -print0 2>/dev/null | sort -z)
    "$BIN/clang++" --target="$CLANG_TARGET" -std=c++17 -O2 -fPIC -shared \
        -fvisibility=hidden -fvisibility-inlines-hidden -static-libstdc++ \
        -ffunction-sections -fdata-sections -ffile-prefix-map="$HOME"=/build -ffile-prefix-map="$ROOT"=/build/quesel \
        -I"$ROOT/tools/jni" -I"$ROOT/third_party/quesel-ocr/include" \
        -I"$ocv_prefix/sdk/native/jni/include" -I"$tess_prefix/include" \
        -Wl,--gc-sections -Wl,--icf=safe -Wl,--exclude-libs,ALL \
        -Wl,--build-id=sha1 -Wl,-z,max-page-size=16384 -Wl,-soname,libquesel_ocr.so \
        -o "$b/libquesel_ocr.so" \
        "$SCRIPT_DIR/quesel_ocr_jni.cpp" "$SCRIPT_DIR/quesel_ocr_anchor.cpp" \
        -Wl,--start-group "${static_libs[@]}" "$sysroot_lib/libc++_static.a" "$sysroot_lib/libc++abi.a" \
        -Wl,--end-group "$NCNN_LIB_DIR/$abi/libncnn.so" \
        -llog -landroid -ldl -lm
    "$BIN/llvm-strip" --strip-unneeded "$b/libquesel_ocr.so"

    ! grep -aqF -e "$HOME/" -e "$ROOT/" "$b/libquesel_ocr.so" || fail "$abi libquesel_ocr.so names the directory it was built in"
    # The only non-system dependency may be libncnn.so, which the APK ships. No libomp,
    # libc++_shared, libstdc++ or other OpenMP runtime.
    needed="$("$BIN/llvm-readelf" -d "$b/libquesel_ocr.so" | awk '/\(NEEDED\)/ { gsub(/[\[\]]/, "", $NF); print $NF }')"
    while IFS= read -r lib; do
        [[ -n "$lib" ]] || continue
        case " libc.so libm.so libdl.so liblog.so libandroid.so libjnigraphics.so libncnn.so " in
            *" $lib "*) ;;
            *) fail "$abi libquesel_ocr.so needs unexpected library $lib" ;;
        esac
    done <<< "$needed"
    defined_omp="$("$BIN/llvm-readelf" --dyn-syms "$b/libquesel_ocr.so" |
        awk '$7 != "UND" && $8 ~ /^(_?__kmpc_|omp_)/ { n++ } END { print n + 0 }')"
    [[ "$defined_omp" -eq 0 ]] ||
        fail "$abi libquesel_ocr.so defines $defined_omp OpenMP symbols (a second runtime)"
    cxx_imports="$("$BIN/llvm-readelf" --dyn-syms -W "$b/libquesel_ocr.so" | awk '$7 == "UND" { print $8 }' |
        grep -E '^(_ZNSt|_ZNKSt|_ZTISt|_ZTVSt|_ZSt|_ZTVN10__cxxabiv|_Znw|_Zna|_Zdl|_Zda|__cxa_(throw|begin|end|allocate|rethrow)|_Unwind|__gxx)' || true)"
    [[ -z "$cxx_imports" ]] || fail "$abi libquesel_ocr.so imports C++ runtime symbols: $(echo $cxx_imports | head -c 300)"
    # Every ncnn symbol the library imports must be exported by the libncnn.so it ships with:
    # a miss only shows at dlopen on the phone (the host test links another ncnn build).
    missing_ncnn="$(comm -23 \
        <("$BIN/llvm-readelf" --dyn-syms -W "$b/libquesel_ocr.so" | awk '$7 == "UND" && $8 ~ /4ncnn/ { print $8 }' | sort -u) \
        <("$BIN/llvm-readelf" --dyn-syms -W "$NCNN_LIB_DIR/$abi/libncnn.so" | awk '$7 != "UND" { print $8 }' | sort -u))"
    [[ -z "$missing_ncnn" ]] || fail "$abi libquesel_ocr.so imports ncnn symbols libncnn.so does not export: $missing_ncnn"
    "$BIN/llvm-readelf" -l "$b/libquesel_ocr.so" | awk '/LOAD/ { if ($NF != "0x4000" && $0 !~ /0x4000$/) bad=1 } END { exit bad }' ||
        fail "$abi libquesel_ocr.so is not 16 KB aligned"

    mkdir -p "$OUT_DIR/$abi"
    cp "$b/libquesel_ocr.so" "$OUT_DIR/$abi/libquesel_ocr.so"
    echo "built $abi: $(stat -c%s "$OUT_DIR/$abi/libquesel_ocr.so") bytes"
done
echo "Quesel OCR Android build finished"
