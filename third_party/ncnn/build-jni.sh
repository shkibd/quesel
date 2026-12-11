#!/usr/bin/env bash
# Builds Quesel's ncnn JNI shim (libquesel_ncnn.so) for one ABI after libncnn.so is installed.
#
#   build-jni.sh <abi> <ndk-dir> <out-dir> <ncnn-dir>
#
# The shim is a separate library so libncnn.so stays exactly the verified upstream build. It
# resolves ncnn's C API with dlsym at run time (see jni/quesel_ncnn_jni.cpp). The C++ runtime is
# linked statically: the APK does not ship libc++_shared.so, and a shared dependency would make
# dlopen fail on every phone.
set -euo pipefail

abi="$1"
ndk="$2"
out="$3"
root="$4"

case "$abi" in
  arm64-v8a) target=aarch64-linux-android30 ;;
  x86_64) target=x86_64-linux-android30 ;;
  *) echo "unsupported ABI: $abi" >&2; exit 2 ;;
esac

bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
"$bin/clang++" \
  --target="$target" -std=c++17 -O2 -fPIC -shared \
  -fvisibility=hidden -fvisibility-inlines-hidden -static-libstdc++ \
  -ffunction-sections -fdata-sections \
  -I"$root/../../tools/jni" \
  -ffile-prefix-map="$root"=/quesel-ncnn-tools \
  -Wl,--gc-sections -Wl,--icf=safe \
  -Wl,--build-id=sha1 -Wl,-z,max-page-size=16384 -Wl,-soname,libquesel_ncnn.so \
  -o "$out/libquesel_ncnn.so" \
  "$root/jni/quesel_ncnn_jni.cpp" "$root/jni/quesel_ncnn_api.cpp"
"$bin/llvm-strip" --strip-unneeded "$out/libquesel_ncnn.so"
# Both packaged libraries must depend only on Android system libraries.
"$root/../../tools/check_android_so.sh" "$bin/llvm-readelf" "$out/libncnn.so" "$out/libquesel_ncnn.so"
