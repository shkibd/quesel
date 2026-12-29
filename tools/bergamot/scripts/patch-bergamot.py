#!/usr/bin/env python3
"""Apply the small, idempotent patches bergamot-translator needs to build with
GCC 16 / CMake 4 on the host and with NDK r30 for Android.

The patches do not change translation behaviour:
  1. marian: do not turn GCC 16's false-positive -Warray-bounds into an error;
  2. marian/quicksand.h: include <cstdint> (GCC 16 no longer gets it transitively);
  3. top-level CMake: add the optional C-API directory (BT_API_DIR);
  4. ssplit/FindPCRE2.cmake: propagate CMAKE_POLICY_VERSION_MINIMUM to the
     ExternalProject that builds bundled PCRE2 (CMake >= 3.5 requirement);
  5. ssplit/FindPCRE2.cmake: bundle PCRE2 10.46 instead of 10.39 (CVE-2022-1586 and
     CVE-2022-1587 were fixed in 10.40, CVE-2025-58050 in 10.46), with the tarball pinned by SHA-256.
"""

import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.environ.get("BERGAMOT_SRC") or os.path.join(ROOT, "build", "bergamot-src")


def patch(path, old, new, marker):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    if marker in text:
        print(f"already patched: {os.path.relpath(path, SRC)}")
        return
    if old not in text:
        raise SystemExit(f"patch anchor not found in {path}: {old!r}")
    with open(path, "w", encoding="utf-8") as f:
        f.write(text.replace(old, new, 1))
    print(f"patched: {os.path.relpath(path, SRC)}")


PCRE2_VERSION = "10.46"
PCRE2_SHA256 = "8d28d7f2c3b970c3a4bf3776bcbb5adfc923183ce74bc8df1ebaad8c1985bd07"


def pin(path, pattern, new):
    """Rewrites the one match of [pattern] to [new], whatever value an earlier run left there."""
    with open(path, encoding="utf-8") as f:
        text = f.read()
    found = re.findall(pattern, text)
    if len(found) != 1:
        raise SystemExit(f"expected one match of {pattern!r} in {path}, found {len(found)}")
    if found[0] == new:
        print(f"already pinned: {os.path.relpath(path, SRC)}")
        return
    with open(path, "w", encoding="utf-8") as f:
        f.write(re.sub(pattern, lambda _: new, text, count=1))
    print(f"pinned: {os.path.relpath(path, SRC)}")


def main():
    if not os.path.isdir(SRC):
        raise SystemExit(f"{SRC} missing; clone bergamot-translator first")
    patch(
        os.path.join(SRC, "3rd_party", "marian-dev", "CMakeLists.txt"),
        'set(CMAKE_GCC_FLAGS "-Wl,--no-as-needed")',
        'set(CMAKE_GCC_FLAGS "-Wl,--no-as-needed -Wno-error=array-bounds")',
        "-Wno-error=array-bounds",
    )
    patch(
        os.path.join(SRC, "3rd_party", "marian-dev", "src", "microsoft", "quicksand.h"),
        "#include <set>\n",
        "#include <set>\n#include <cstdint>\n",
        "#include <cstdint>",
    )
    patch(
        os.path.join(SRC, "CMakeLists.txt"),
        "add_subdirectory(3rd_party)\nadd_subdirectory(src)\n",
        "add_subdirectory(3rd_party)\nadd_subdirectory(src)\n\n"
        "if(BT_API_DIR)\n  add_subdirectory(${BT_API_DIR} bt-api)\nendif()\n",
        "if(BT_API_DIR)",
    )
    patch(
        os.path.join(SRC, "3rd_party", "ssplit-cpp", "cmake", "FindPCRE2.cmake"),
        "    -DCMAKE_BUILD_TYPE=Release\n",
        "    -DCMAKE_BUILD_TYPE=Release\n    -DCMAKE_POLICY_VERSION_MINIMUM=3.5\n",
        "CMAKE_POLICY_VERSION_MINIMUM",
    )
    pcre2 = os.path.join(SRC, "3rd_party", "ssplit-cpp", "cmake", "FindPCRE2.cmake")
    # Whatever version an earlier run of this script left (10.39 upstream, 10.45 before), the
    # version and its pinned hash are rewritten together to the current pair.
    pin(pcre2, r'set\(PCRE2_VERSION "[0-9.]+"\)', f'set(PCRE2_VERSION "{PCRE2_VERSION}")')
    patch(pcre2, "https://github.com/PhilipHazel/pcre2/releases/download/",
          "https://github.com/PCRE2Project/pcre2/releases/download/", "PCRE2Project")
    pin(pcre2, r"    URL \$\{PCRE2_URL\}\n(?:    URL_HASH SHA256=[0-9a-f]+\n)?",
        "    URL ${PCRE2_URL}\n    URL_HASH SHA256=" + PCRE2_SHA256 + "\n")
    # Clang 21 rejects a constexpr enum value outside the enum's range; the
    # sentencepiece trainer (not used for inference) has exactly that.
    patch(
        os.path.join(SRC, "3rd_party", "marian-dev", "src", "3rd_party",
                     "sentencepiece", "src", "trainer_interface.cc"),
        "  constexpr unicode_script::ScriptType kAnyType =\n"
        "      static_cast<unicode_script::ScriptType>(-1);",
        "  const unicode_script::ScriptType kAnyType =\n"
        "      static_cast<unicode_script::ScriptType>(-1);",
        "const unicode_script::ScriptType kAnyType",
    )
    # faiss only pulls in x86 intrinsics on Apple; libc++ on Android does not
    # drag them in transitively, so __m128 is unknown for x86_64 Android.
    patch(
        os.path.join(SRC, "3rd_party", "marian-dev", "src", "3rd_party",
                     "faiss", "VectorTransform.h"),
        "#if defined(__APPLE__) && !defined(__arm64__)\n"
        "#include <x86intrin.h>\n"
        "#endif",
        "#if (defined(__APPLE__) && !defined(__arm64__)) || defined(__SSE__)\n"
        "#include <x86intrin.h>\n"
        "#endif",
        "defined(__SSE__)",
    )
    # One copy of the weights for all worker threads, packed once (patches/README.md).
    marian = os.path.join(SRC, "3rd_party", "marian-dev")
    diff = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "patches", "marian-arm-shared-weights.patch")
    git = ["git", "-C", marian, "apply"]
    if subprocess.run(git + ["--reverse", "--check", diff], stderr=subprocess.DEVNULL).returncode != 0:
        subprocess.run(git + [diff], check=True)


if __name__ == "__main__":
    main()
