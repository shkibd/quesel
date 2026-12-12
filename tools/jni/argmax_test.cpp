// Host test of qn::argmaxRow against the scalar loop it replaced (quesel_ncnn_shim.h). Rows are
// random with many ties and all block/tie edge cases; the index and the score bits must match.
// Run:
//   J=$(dirname $(dirname $(readlink -f $(which javac))))
//   g++ -std=c++17 -O2 -I$J/include -I$J/include/linux -Itools/jni -Ithird_party/ncnn/jni
//       tools/jni/argmax_test.cpp -o /tmp/argmax_test && /tmp/argmax_test
#include <jni.h>
#include <cstdio>
#include <cstring>
#include <limits>
#include <random>
#include <vector>
#include "quesel_ncnn_shim.h"

namespace {

// Exactly the scalar loop argmaxRow replaced (421d694: third_party/ncnn/jni/quesel_ncnn_api.cpp).
void oldArgmax(const float* row, int classes, jint* bestClass, jfloat* bestScore) {
    int best = 0;
    float score = row[0];
    for (int k = 1; k < classes; ++k) {
        if (row[k] > score) {
            score = row[k];
            best = k;
        }
    }
    *bestClass = best;
    *bestScore = score;
}

bool sameBits(float a, float b) { return std::memcmp(&a, &b, sizeof(float)) == 0; }

int compare(const float* row, int classes, const char* what) {
    jint oldClass = -1, newClass = -1;
    jfloat oldScore = 0, newScore = 0;
    oldArgmax(row, classes, &oldClass, &oldScore);
    qn::argmaxRow(row, classes, &newClass, &newScore);
    if (oldClass != newClass || !sameBits(oldScore, newScore)) {
        std::printf("FAIL %s: classes %d, old (%d, %.9g), new (%d, %.9g)\n",
                    what, classes, oldClass, oldScore, newClass, newScore);
        return 1;
    }
    return 0;
}

/** Structured rows: all sizes around the 64-value block boundary and the zero sign. */
int structured() {
    int bad = 0;
    const int sizes[] = {1, 2, 3, 4, 5, 63, 64, 65, 127, 128, 129, 255, 256, 257, 1000, 4097};
    for (int classes : sizes) {
        std::vector<float> row(static_cast<size_t>(classes));
        auto run = [&](const char* what) { bad += compare(row.data(), classes, what); };
        for (float v : {0.0f, -1.0f, 1.0f}) {
            std::fill(row.begin(), row.end(), v);
            run("all equal");
        }
        for (int i = 0; i < classes; ++i) row[static_cast<size_t>(i)] = static_cast<float>(i) / 16.0f;
        run("increasing");
        for (int i = 0; i < classes; ++i) row[static_cast<size_t>(i)] = static_cast<float>(classes - i) / 16.0f;
        run("decreasing");
        std::fill(row.begin(), row.end(), -1.0f);
        row[0] = 2.0f;
        run("max first");
        row[0] = -1.0f;
        row[static_cast<size_t>(classes - 1)] = 2.0f;
        run("max last");
        row[static_cast<size_t>(classes - 1)] = -1.0f;
        row[static_cast<size_t>(classes / 2)] = 2.0f;
        run("max middle");
        // A tie that spans two blocks: the earliest occurrence must win.
        std::fill(row.begin(), row.end(), 0.5f);
        row[63 % classes] = 1.5f;
        row[static_cast<size_t>(classes - 1)] = 1.5f;
        run("tie across blocks");
        // -0.0 and +0.0 compare equal; the first one and its exact score bits must win.
        std::fill(row.begin(), row.end(), -0.0f);
        row[static_cast<size_t>(classes - 1)] = 0.0f;
        run("-0 then +0");
        std::fill(row.begin(), row.end(), 0.0f);
        row[static_cast<size_t>(classes - 1)] = -0.0f;
        run("+0 then -0");
    }
    return bad;
}

/** NaN rows exercise the exact scalar fallback (NaN at 0 wins, later NaNs are ignored). */
int nanRows() {
    int bad = 0;
    const float nan = std::numeric_limits<float>::quiet_NaN();
    for (int classes : {1, 4, 64, 65, 300}) {
        std::vector<float> row(static_cast<size_t>(classes), 0.25f);
        for (int at : {0, 1, classes / 2, classes - 1}) {
            std::fill(row.begin(), row.end(), 0.25f);
            row[static_cast<size_t>(at)] = nan;
            bad += compare(row.data(), classes, "NaN");
        }
    }
    return bad;
}

int randomRows() {
    int bad = 0;
    std::mt19937 rng(20261211);
    for (int round = 0; round < 4000; ++round) {
        const int classes = 1 + static_cast<int>(rng() % 5000);
        std::vector<float> row(static_cast<size_t>(classes));
        const bool continuous = round % 7 == 0;
        for (int i = 0; i < classes; ++i) {
            row[static_cast<size_t>(i)] = continuous
                ? static_cast<float>(static_cast<int>(rng() % 2001) - 1000) / 64.0f
                : static_cast<float>(static_cast<int>(rng() % 17) - 8) / 8.0f;
        }
        bad += compare(row.data(), classes, "random");
        if (bad > 20) return bad;  // enough evidence; do not print thousands of lines
    }
    return bad;
}

}  // namespace

int main() {
    const int bad = structured() + nanRows() + randomRows();
    std::printf(bad ? "%d failures\n" : "all ok\n", bad);
    return bad;
}
