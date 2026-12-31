#!/usr/bin/env bash
# Builds the Quesel OCR JNI shim and its dependencies for the desktop core tests (Linux).
#
#   tools/quesel_ocr_jni_host.sh [fixture-dir]
#
# Outputs, next to the exported Quesel OCR fixtures (all gitignored):
#   <fixture-dir>/libquesel_ocr.so, libncnn.so, libncnn.so.1
#     Host build of the shim with the same pinned versions as the Android app:
#     opencv-mobile 4.14.0 (core, imgproc, imgcodecs), leptonica 1.87.0,
#     tesseract 5.5.1 and ncnn 20261020 with Quesel's patches. This is the
#     production host binding used by the engine tests and the tolerance parity
#     test.
#   <fixture-dir>/system/libquesel_ocr.so (+ libncnn.so symlinks)
#     Optional exact-parity host build: when pkg-config finds a system OpenCV 5
#     (opencv5) or 4 (opencv4), the engine and shim link it instead of the
#     pinned opencv-mobile, and the shim is compiled with QUESEL_OCR_NO_FP16
#     and the test-only JNI class QueselOcrSystemJni. The engine's host parity
#     reference JSONL was produced with that system OpenCV and fp16 off, so
#     this build matches it line by line and within 1 px in the exact test.
# Everything is built from the pinned source releases downloaded into
# app/build/quesel-ocr/sources (and app/build/ncnn for the ncnn zip) when missing.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(realpath -m "${1:-$ROOT/core/fixtures/quesel-ocr}")"
SOURCES="$(realpath -m "${QUESEL_OCR_SOURCES:-$ROOT/app/build/quesel-ocr/sources}")"
NCNN_ZIP="$(realpath -m "${QUESEL_OCR_NCNN_ZIP:-$ROOT/app/build/ncnn/ncnn-20261020-full-source.zip}")"
WORK="$(realpath -m "${QUESEL_OCR_HOST_WORK:-$ROOT/app/build/quesel-ocr/host}")"
SYSTEM_OUT="$OUT/system"
JOBS="$(nproc)"
CXX="${CXX:-c++}"

OCV_ZIP="opencv-mobile-4.14.0.zip"; OCV_URL="https://github.com/nihui/opencv-mobile/releases/download/v38/$OCV_ZIP"
OCV_SHA="719525107ab77b23be17eeb112a4f0a24d70ffdde77811d2bab6ae137266c183"
OCV5_SHA="954937f0f995ca8b94eef2ea818c2c34b76ce922d0210916cd454ad5e4af7f8a"
LEPT_TAR="leptonica-1.87.0.tar.gz"; LEPT_URL="https://github.com/DanBloomberg/leptonica/releases/download/1.87.0/$LEPT_TAR"
LEPT_SHA="c73363397f96eb1295602bf44d708a994ad42046c791bf03ea0505d829bdb6a7"
TESS_TAR="tesseract-5.5.1.tar.gz"; TESS_URL="https://github.com/tesseract-ocr/tesseract/archive/refs/tags/5.5.1.tar.gz"
TESS_SHA="a7a3f2a7420cb6a6a94d80c24163e183cf1d2f1bed2df3bbc397c81808a57237"
NCNN_SHA="699d9acc67489eee0993a551ca1ebc247bbf0f4e33babe1dec810e6a9a52b988"
NCNN_URL="https://github.com/Tencent/ncnn/releases/download/20261020/ncnn-20261020-full-source.zip"

fail() { echo "ERROR: $*" >&2; exit 1; }
need_sha() {  # file sha url
    local f="$1" sha="$2" url="$3"
    if [[ ! -f "$f" ]] || [[ "$(sha256sum "$f" | awk '{print $1}')" != "$sha" ]]; then
        mkdir -p "$(dirname "$f")"
        command -v curl >/dev/null 2>&1 || fail "missing $f and curl is not installed"
        rm -f "$f"
        curl -fsSL -o "$f" "$url"
        [[ "$(sha256sum "$f" | awk '{print $1}')" == "$sha" ]] ||
            fail "$f does not match its pinned SHA-256"
    fi
}

need_sha "$SOURCES/$OCV_ZIP" "$OCV_SHA" "$OCV_URL"
need_sha "$SOURCES/$LEPT_TAR" "$LEPT_SHA" "$LEPT_URL"
need_sha "$SOURCES/$TESS_TAR" "$TESS_SHA" "$TESS_URL"
need_sha "$NCNN_ZIP" "$NCNN_SHA" "$NCNN_URL"

mkdir -p "$OUT" "$WORK/src"
if [[ ! -d "$WORK/src/opencv-mobile-4.14.0" || ! -d "$WORK/src/leptonica-1.87.0" ||
      ! -d "$WORK/src/tesseract-5.5.1" || ! -d "$WORK/src/ncnn" ]]; then
    rm -rf "$WORK/src"
    mkdir -p "$WORK/src/ncnn-extract"
    unzip -q "$SOURCES/$OCV_ZIP" -d "$WORK/src"
    tar xzf "$SOURCES/$LEPT_TAR" -C "$WORK/src"
    tar xzf "$SOURCES/$TESS_TAR" -C "$WORK/src"
    unzip -q "$NCNN_ZIP" -d "$WORK/src/ncnn-extract"
    if [[ -f "$WORK/src/ncnn-extract/CMakeLists.txt" ]]; then
        mv "$WORK/src/ncnn-extract" "$WORK/src/ncnn"
    else
        tops=("$WORK/src"/ncnn-extract/*/)
        [[ ${#tops[@]} -eq 1 && -f "${tops[0]}CMakeLists.txt" ]] || fail "ncnn zip layout"
        mv "${tops[0]%/}" "$WORK/src/ncnn"; rm -rf "$WORK/src/ncnn-extract"
    fi
    shopt -s nullglob
    for p in "$ROOT/third_party/ncnn/patches"/*.patch; do
        patch -d "$WORK/src/ncnn" -p1 --fuzz=0 -s < "$p" ||
            fail "ncnn patch failed: $(basename "$p")"
    done
    shopt -u nullglob
fi
OCV_SRC="$WORK/src/opencv-mobile-4.14.0"
LEPT_SRC="$WORK/src/leptonica-1.87.0"
TESS_SRC="$WORK/src/tesseract-5.5.1"
NCNN_SRC="$WORK/src/ncnn"
common_flags=(-G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    -DCMAKE_C_FLAGS="-ffunction-sections -fdata-sections -fvisibility=hidden"
    -DCMAKE_CXX_FLAGS="-ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden")

echo "== host ncnn 20261020 (patched, shared, OpenMP on)"
NCNN_PREFIX="$WORK/ncnn-prefix"
if [[ ! -f "$NCNN_PREFIX/lib/libncnn.so" ]]; then
    cmake -S "$NCNN_SRC" -B "$WORK/ncnn-build" "${common_flags[@]}" \
        -DCMAKE_INSTALL_PREFIX="$NCNN_PREFIX" \
        -DNCNN_VERSION=20261020 -DNCNN_VERSION_STRING=1.0.20261020 -DNCNN_VULKAN=OFF \
        -DNCNN_SHARED_LIB=ON -DNCNN_C_API=ON -DNCNN_BUILD_TOOLS=OFF -DNCNN_BUILD_EXAMPLES=OFF \
        -DNCNN_BUILD_BENCHMARK=OFF -DNCNN_BUILD_TESTS=OFF -DNCNN_PYTHON=OFF -DNCNN_INT8=OFF \
        -DNCNN_PIXEL=OFF -DNCNN_PIXEL_ROTATE=OFF -DNCNN_PIXEL_AFFINE=OFF \
        -DNCNN_PIXEL_DRAWING=OFF -DNCNN_OPENMP=ON -DNCNN_THREADS=ON \
        -DCMAKE_SHARED_LINKER_FLAGS="-Wl,--gc-sections" > "$WORK/ncnn-cfg.log" 2>&1 ||
        { tail -40 "$WORK/ncnn-cfg.log" >&2; fail "host ncnn configure"; }
    cmake --build "$WORK/ncnn-build" -j "$JOBS" > "$WORK/ncnn-build.log" 2>&1 ||
        { tail -40 "$WORK/ncnn-build.log" >&2; fail "host ncnn build"; }
    cmake --install "$WORK/ncnn-build" > "$WORK/ncnn-install.log" 2>&1 || fail "host ncnn install"
fi
[[ -f "$NCNN_PREFIX/lib/libncnn.so" ]] || fail "host libncnn.so missing"
NCNN_CONFIG_DIR="$(dirname "$(find "$NCNN_PREFIX" -name ncnnConfig.cmake | head -1)")"

echo "== pinned host opencv-mobile 4.14.0 (static core, imgproc, imgcodecs)"
OCV_SRC_PREFIX="$WORK/opencv-prefix"
if [[ ! -f "$OCV_SRC_PREFIX/lib/libopencv_imgcodecs.a" ]]; then
    rm -rf "$WORK/opencv-build"
    # opencv-mobile's no-gpu patch removes UMat, which its unbuilt imgcodecs module still
    # mentions in three generic imwrite/imencode input checks. Drop those checks in the
    # extracted build copy so the module compiles (no codec libraries are enabled).
    sed -i 's/ || _img.isUMatVector()//g' "$OCV_SRC/modules/imgcodecs/src/loadsave.cpp"
    mapfile -t OCV_OPTIONS < "$OCV_SRC/options.txt"
    cmake -S "$OCV_SRC" -B "$WORK/opencv-build" "${common_flags[@]}" \
        "${OCV_OPTIONS[@]}" \
        -DBUILD_LIST=core,imgproc,imgcodecs -DBUILD_opencv_imgcodecs=ON \
        -DCMAKE_INSTALL_PREFIX="$OCV_SRC_PREFIX" \
        -DBUILD_SHARED_LIBS=OFF -DBUILD_JAVA=OFF -DWITH_OPENCL=OFF -DWITH_OPENCL_SVM=OFF \
        -DWITH_OPENMP=OFF -DWITH_GTK=OFF -DWITH_QT=OFF -DWITH_FFMPEG=OFF -DWITH_V4L=OFF \
        -DWITH_LAPACK=OFF -DOPENCV_SKIP_PYTHON_LOADER=ON \
        > "$WORK/opencv-cfg.log" 2>&1 || { tail -50 "$WORK/opencv-cfg.log" >&2; fail "opencv configure"; }
    cmake --build "$WORK/opencv-build" -j "$JOBS" > "$WORK/opencv-build.log" 2>&1 ||
        { tail -50 "$WORK/opencv-build.log" >&2; fail "opencv build"; }
    cmake --install "$WORK/opencv-build" > "$WORK/opencv-install.log" 2>&1 || fail "opencv install"
fi
OCV_CONFIG_DIR="$(dirname "$(find "$OCV_SRC_PREFIX" -name OpenCVConfig.cmake | head -1)")"
OCV_INCLUDE_DIR="$(dirname "$(dirname "$(find "$OCV_SRC_PREFIX" -path '*/opencv2/core.hpp' | head -1)")")"
[[ -f "$OCV_CONFIG_DIR/OpenCVConfig.cmake" ]] || fail "pinned OpenCV config missing"

echo "== host leptonica 1.87.0 + tesseract 5.5.1 (static)"
TESS_PREFIX="$WORK/tess-prefix"
if [[ ! -f "$TESS_PREFIX/lib/libtesseract.a" ]]; then
    cmake -S "$LEPT_SRC" -B "$WORK/leptonica-build" "${common_flags[@]}" \
        -DCMAKE_INSTALL_PREFIX="$TESS_PREFIX" \
        -DBUILD_SHARED_LIBS=OFF -DBUILD_PROG=OFF -DSW_BUILD=OFF \
        -DENABLE_ZLIB=OFF -DENABLE_PNG=OFF -DENABLE_GIF=OFF -DENABLE_JPEG=OFF \
        -DENABLE_TIFF=OFF -DENABLE_WEBP=OFF -DENABLE_OPENJPEG=OFF \
        > "$WORK/leptonica-cfg.log" 2>&1 || { tail -40 "$WORK/leptonica-cfg.log" >&2; fail "leptonica configure"; }
    cmake --build "$WORK/leptonica-build" -j "$JOBS" > "$WORK/leptonica-build.log" 2>&1 ||
        { tail -40 "$WORK/leptonica-build.log" >&2; fail "leptonica build"; }
    cmake --install "$WORK/leptonica-build" > "$WORK/leptonica-install.log" 2>&1 || fail "leptonica install"
    cmake -S "$TESS_SRC" -B "$WORK/tesseract-build" "${common_flags[@]}" \
        -DCMAKE_INSTALL_PREFIX="$TESS_PREFIX" \
        -DCMAKE_CXX_FLAGS="-DTESSERACT_DISABLE_DEBUG_FONTS -DTESSERACT_IMAGEDATA_AS_PIX -ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden" \
        -DLeptonica_DIR="$TESS_PREFIX/lib/cmake/leptonica" \
        -DBUILD_SHARED_LIBS=OFF -DBUILD_TRAINING_TOOLS=OFF -DBUILD_TESTS=OFF \
        -DGRAPHICS_DISABLED=ON -DDISABLED_LEGACY_ENGINE=ON -DDISABLE_ARCHIVE=ON \
        -DDISABLE_CURL=ON -DDISABLE_TIFF=ON -DOPENMP_BUILD=OFF -DSW_BUILD=OFF \
        -DENABLE_NATIVE=OFF -DINSTALL_CONFIGS=OFF -DENABLE_LTO=OFF \
        > "$WORK/tesseract-cfg.log" 2>&1 || { tail -50 "$WORK/tesseract-cfg.log" >&2; fail "tesseract configure"; }
    cmake --build "$WORK/tesseract-build" -j "$JOBS" > "$WORK/tesseract-build.log" 2>&1 ||
        { tail -40 "$WORK/tesseract-build.log" >&2; fail "tesseract build"; }
    cmake --install "$WORK/tesseract-build" > "$WORK/tesseract-install.log" 2>&1 || fail "tesseract install"
fi
[[ -f "$TESS_PREFIX/lib/libtesseract.a" && -f "$TESS_PREFIX/lib/libleptonica.a" ]] ||
    fail "host tesseract/leptonica archives missing"

echo "== host Quesel OCR static library and its unit tests (pinned opencv-mobile 4.14.0)"
# The routing tests read PNG pages, which this OpenCV cannot: they run with the system's below.
cmake -S "$ROOT/third_party/quesel-ocr" -B "$WORK/engine-build" "${common_flags[@]}" \
    -DQUESEL_OCR_ANDROID=OFF -DQUESEL_OCR_TESS=ON -DQUESEL_OCR_TESS_ROOT="$TESS_PREFIX" -DQUESEL_OCR_MNN=OFF \
    -Dncnn_DIR="$NCNN_CONFIG_DIR" -DOpenCV_DIR="$OCV_CONFIG_DIR" \
    > "$WORK/engine-cfg.log" 2>&1 || { tail -60 "$WORK/engine-cfg.log" >&2; fail "host Quesel OCR configure"; }
cmake --build "$WORK/engine-build" -j "$JOBS" \
    --target quesel_ocr test_ctc_align test_options test_ar_space test_bounded_pool test_collapse_map \
    test_rtl_text test_lang_route test_number_merge test_resize_guard \
    test_word_space test_missed_text test_side_text test_reading_order test_span_reread test_keep_rule \
    test_line_rules test_lineseg test_restack test_ar_crop \
    > "$WORK/engine-build.log" 2>&1 || { tail -60 "$WORK/engine-build.log" >&2; fail "host Quesel OCR build"; }
LD_LIBRARY_PATH="$NCNN_PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" \
    ctest --test-dir "$WORK/engine-build" -E '^routing' -V --output-on-failure | tee "$WORK/quesel-ocr-cpp-tests.log"

JAVAC="$(readlink -f "$(command -v javac)")"
JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$JAVAC")")}"
[[ -f "$JAVA_HOME/include/jni.h" ]] || fail "jni.h not found under $JAVA_HOME/include (set JAVA_HOME)"
JNI_INCLUDES=(-I"$JAVA_HOME/include" -I"$ROOT/tools/jni")
case "$(uname -s)" in
    Linux) JNI_INCLUDES+=(-I"$JAVA_HOME/include/linux") ;;
    Darwin) JNI_INCLUDES+=(-I"$JAVA_HOME/include/darwin") ;;
esac

link_host_shim() {  # $1 out .so, $2 engine .a, $3 opencv include, $4 opencv link flags (array)
    local out="$1" engine="$2" ocv_inc="$3"; shift 3
    local libs=("$engine" "$TESS_PREFIX/lib/libtesseract.a" "$TESS_PREFIX/lib/libleptonica.a")
    while IFS= read -r -d '' f; do libs+=("$f"); done < <(find "$OCV_STATIC_ROOT" -name '*.a' -print0 2>/dev/null | sort -z)
    "$CXX" -std=c++17 -O2 -fPIC -shared -fvisibility=hidden -fvisibility-inlines-hidden \
        "${JNI_INCLUDES[@]}" \
        -I"$ROOT/third_party/quesel-ocr/include" -I"$ocv_inc" -I"$TESS_PREFIX/include" \
        "${EXTRA_SHIM_DEFINES[@]}" -ffunction-sections -fdata-sections \
        -Wl,--gc-sections -Wl,-soname,libquesel_ocr.so -Wl,-rpath,'$ORIGIN' \
        -o "$out" "$ROOT/third_party/quesel-ocr-jni/quesel_ocr_jni.cpp" \
        "$ROOT/third_party/quesel-ocr-jni/quesel_ocr_anchor.cpp" \
        -Wl,--start-group "${libs[@]}" -Wl,--end-group \
        "$@" "$NCNN_PREFIX/lib/libncnn.so" -fopenmp -ldl -lm -lpthread
}

echo "== pinned host link libquesel_ocr.so"
OCV_STATIC_ROOT="$OCV_SRC_PREFIX"
EXTRA_SHIM_DEFINES=()
link_host_shim "$OUT/libquesel_ocr.so" "$WORK/engine-build/libquesel_ocr.a" "$OCV_INCLUDE_DIR"
cp -f "$NCNN_PREFIX/lib/libncnn.so.1" "$OUT/libncnn.so.1"
ln -sf libncnn.so.1 "$OUT/libncnn.so"

# Optional exact-parity build against the system OpenCV the reference CLI was generated with.
SYS_PKG=""
if command -v pkg-config >/dev/null 2>&1; then
    if pkg-config --exists opencv5; then SYS_PKG="opencv5"
    elif pkg-config --exists opencv4; then SYS_PKG="opencv4"; fi
fi
if [[ -n "$SYS_PKG" ]]; then
    SYS_PREFIX="$(pkg-config --variable=prefix "$SYS_PKG")"
    SYS_CFG_DIR="$(find "$SYS_PREFIX/lib" "$SYS_PREFIX/lib64" "$SYS_PREFIX/share" \
        -maxdepth 4 -name OpenCVConfig.cmake 2>/dev/null | head -1 | xargs -r dirname)"
    if [[ -n "$SYS_CFG_DIR" && -f "$SYS_CFG_DIR/OpenCVConfig.cmake" ]]; then
        echo "== system $SYS_PKG ($(pkg-config --modversion "$SYS_PKG")) exact-parity static library"
        rm -rf "$WORK/engine-system"
        # The system config may require OpenCV's flann module as a dependency of core; let
        # CMake resolve the COMPONENTS list the engine asks for.
        if [[ "$SYS_PKG" == "opencv5" ]]; then
            rm -rf "$WORK/ncnn-cmake-noomp"
            mkdir -p "$WORK/ncnn-cmake-noomp"
            cat > "$WORK/ncnn-cmake-noomp/ncnnConfig.cmake" <<EOF
set(ncnn_FOUND TRUE)
if(NOT TARGET ncnn)
  add_library(ncnn SHARED IMPORTED)
  set_target_properties(ncnn PROPERTIES
    IMPORTED_LOCATION "$NCNN_PREFIX/lib/libncnn.so"
    INTERFACE_INCLUDE_DIRECTORIES "$NCNN_PREFIX/include/ncnn")
endif()
EOF
            NCNN_ENGINE_DIR="$WORK/ncnn-cmake-noomp"
        else
            NCNN_ENGINE_DIR="$NCNN_CONFIG_DIR"
        fi
        cmake -S "$ROOT/third_party/quesel-ocr" -B "$WORK/engine-system" -G Ninja \
            -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
            -DQUESEL_OCR_ANDROID=OFF -DQUESEL_OCR_TESS=ON -DQUESEL_OCR_TESS_ROOT="$TESS_PREFIX" \
            -DQUESEL_OCR_MNN=OFF -Dncnn_DIR="$NCNN_ENGINE_DIR" -DOpenCV_DIR="$SYS_CFG_DIR" \
            -DQUESEL_OCR_MODEL_ROOT="$OUT/models" \
            > "$WORK/engine-system-cfg.log" 2>&1 ||
            { tail -40 "$WORK/engine-system-cfg.log" >&2; fail "system OpenCV engine configure"; }
        cmake --build "$WORK/engine-system" -j "$JOBS" --target quesel_ocr quesel_ocr_cli > "$WORK/engine-system-build.log" 2>&1 ||
            { tail -40 "$WORK/engine-system-build.log" >&2; fail "system OpenCV engine build"; }
        LD_LIBRARY_PATH="$NCNN_PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" \
            ctest --test-dir "$WORK/engine-system" -R '^routing' --output-on-failure || fail "script routing tests"
        mapfile -t SYS_LIBS < <(for l in imgcodecs imgproc core geometry; do
            pkg-config --libs "$SYS_PKG" | tr ' ' '\n' | grep -Fx -- "-lopencv_$l" || true
        done)
        OCV_STATIC_ROOT="$WORK/no-static-opencv"
        EXTRA_SHIM_DEFINES=(
            '-DQUESEL_OCR_JNI_CLASS="org/quesel/core/queselocr/QueselOcrSystemJni"'
            -DQUESEL_OCR_NO_FP16=1)
        mkdir -p "$SYSTEM_OUT"
        SYS_INC="$(pkg-config --cflags-only-I "$SYS_PKG" | sed 's/^-I//; s/ .*//')"
        [[ -d "$SYS_INC/opencv2" ]] || fail "system OpenCV include directory not found: $SYS_INC"
        "$CXX" -std=c++17 -O2 -fPIC -shared -fvisibility=hidden -fvisibility-inlines-hidden \
            "${JNI_INCLUDES[@]}" \
            -I"$ROOT/third_party/quesel-ocr/include" -I"$SYS_INC" -I"$TESS_PREFIX/include" \
            "${EXTRA_SHIM_DEFINES[@]}" -ffunction-sections -fdata-sections \
            -Wl,--gc-sections -Wl,-soname,libquesel_ocr.so -Wl,-rpath,'$ORIGIN' \
            -o "$SYSTEM_OUT/libquesel_ocr.so" "$ROOT/third_party/quesel-ocr-jni/quesel_ocr_jni.cpp" \
            "$ROOT/third_party/quesel-ocr-jni/quesel_ocr_anchor.cpp" \
            -Wl,--start-group "$WORK/engine-system/libquesel_ocr.a" \
                "$TESS_PREFIX/lib/libtesseract.a" "$TESS_PREFIX/lib/libleptonica.a" -Wl,--end-group \
            "${SYS_LIBS[@]}" "$NCNN_PREFIX/lib/libncnn.so" -fopenmp -ldl -lm -lpthread
        ln -sf ../libncnn.so.1 "$SYSTEM_OUT/libncnn.so.1"
        ln -sf ../libncnn.so "$SYSTEM_OUT/libncnn.so"
        echo "system exact-parity shim built: $SYSTEM_OUT/libquesel_ocr.so"
    else
        echo "system $SYS_PKG found but OpenCVConfig.cmake was not located; skipping exact build"
    fi
else
    echo "no system OpenCV (pkg-config opencv5/opencv4); skipping exact-parity host build"
fi

echo "built $OUT/libquesel_ocr.so ($(stat -c%s "$OUT/libquesel_ocr.so") bytes)"
echo "built $OUT/libncnn.so.1 ($(stat -c%s "$OUT/libncnn.so.1") bytes)"
