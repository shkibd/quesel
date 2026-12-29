#!/usr/bin/env bash
# Fails when a shared library we build needs a library the APK does not ship, or names the
# directory it was built in (and with it the user).
#
#   check_android_so.sh <llvm-readelf> <lib.so>...
#
# Only Android system libraries may appear as NEEDED: the platform provides them on every
# device. libjnigraphics.so is part of that set (ncnn's pixel code links it); anything else
# (libc++_shared, libstdc++, libomp, ...) would make dlopen fail on a phone.
set -euo pipefail

readelf="$1"
root="$(cd "$(dirname "$0")/.." && pwd)"
shift
allowed="libc.so libm.so libdl.so liblog.so libandroid.so libjnigraphics.so"
fail=0
for so in "$@"; do
  if grep -aqF -e "${HOME:?}/" -e "$root/" "$so"; then echo "ERROR: $so contains paths of this computer (tools/jni/neutral-paths.cmake)" >&2; fail=1; fi
  while read -r lib; do
    [ -n "$lib" ] || continue
    case " $allowed " in
      *" $lib "*) ;;
      *) echo "ERROR: $so needs $lib, which the APK does not ship" >&2; fail=1 ;;
    esac
  done < <("$readelf" -d "$so" | awk '/\(NEEDED\)/ { gsub(/[\[\]]/, "", $NF); print $NF }')
done
exit "$fail"
