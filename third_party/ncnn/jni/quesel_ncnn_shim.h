// Shared declarations of the ncnn JNI shim (quesel_ncnn_*.cpp).
//
// The shim is Quesel's own code, built as libquesel_ncnn.so next to the pinned libncnn.so, so
// the upstream library stays exactly what third_party/ncnn/build.sh verifies. ncnn's C API is
// resolved with dlsym at run time instead of a link-time dependency: the desktop test fixture is
// the stock Ubuntu build, whose SONAME (libncnn.so.1) differs from the file name the fixture
// script gives it, while the app's native library directory already lets the linker find
// libncnn.so. Kotlin passes the desktop path; the app passes null and the shim opens libncnn.so.

#ifndef QUESEL_NCNN_SHIM_H
#define QUESEL_NCNN_SHIM_H

#include <jni.h>

#include "quesel_jni_strings.h"

#include <cstddef>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

extern "C" {
typedef struct __ncnn_allocator_t* ncnn_allocator_t;
typedef struct __ncnn_option_t* ncnn_option_t;
typedef struct __ncnn_mat_t* ncnn_mat_t;
typedef struct __ncnn_net_t* ncnn_net_t;
typedef struct __ncnn_extractor_t* ncnn_extractor_t;
}

namespace qn {

// The subset of ncnn's C API the OCR paths call (src/c_api.h of ncnn 20261020). Fields keep the
// C names so the resolver can look each one up by its own name.
struct Api {
    ncnn_allocator_t (*ncnn_allocator_create_pool_allocator)();
    ncnn_allocator_t (*ncnn_allocator_create_unlocked_pool_allocator)();
    void (*ncnn_allocator_destroy)(ncnn_allocator_t);
    ncnn_option_t (*ncnn_option_create)();
    void (*ncnn_option_destroy)(ncnn_option_t);
    void (*ncnn_option_set_num_threads)(ncnn_option_t, int);
    void (*ncnn_option_set_blob_allocator)(ncnn_option_t, ncnn_allocator_t);
    void (*ncnn_option_set_workspace_allocator)(ncnn_option_t, ncnn_allocator_t);
    void (*ncnn_option_set_use_fp16_arithmetic)(ncnn_option_t, int);
    void (*ncnn_option_set_use_fp16_storage)(ncnn_option_t, int);
    void (*ncnn_option_set_use_fp16_packed)(ncnn_option_t, int);
    void (*ncnn_option_set_use_local_pool_allocator)(ncnn_option_t, int);
    ncnn_net_t (*ncnn_net_create)();
    void (*ncnn_net_destroy)(ncnn_net_t);
    void (*ncnn_net_set_option)(ncnn_net_t, ncnn_option_t);
    int (*ncnn_net_load_param)(ncnn_net_t, const char*);
    // The text must be null-terminated; the shim copies the asset bytes and adds the terminator.
    int (*ncnn_net_load_param_memory)(ncnn_net_t, const char*);
    int (*ncnn_net_load_model)(ncnn_net_t, const char*);
    const char* (*ncnn_net_get_input_name)(const ncnn_net_t, int);
    int (*ncnn_net_get_output_count)(const ncnn_net_t);
    const char* (*ncnn_net_get_output_name)(const ncnn_net_t, int);
    ncnn_extractor_t (*ncnn_extractor_create)(ncnn_net_t);
    void (*ncnn_extractor_destroy)(ncnn_extractor_t);
    int (*ncnn_extractor_input)(ncnn_extractor_t, const char*, const ncnn_mat_t);
    int (*ncnn_extractor_extract)(ncnn_extractor_t, const char*, ncnn_mat_t*);
    ncnn_mat_t (*ncnn_mat_create_1d)(int, ncnn_allocator_t);
    ncnn_mat_t (*ncnn_mat_create_2d)(int, int, ncnn_allocator_t);
    ncnn_mat_t (*ncnn_mat_create_3d)(int, int, int, ncnn_allocator_t);
    void (*ncnn_mat_destroy)(ncnn_mat_t);
    int (*ncnn_mat_get_dims)(const ncnn_mat_t);
    int (*ncnn_mat_get_w)(const ncnn_mat_t);
    int (*ncnn_mat_get_h)(const ncnn_mat_t);
    int (*ncnn_mat_get_c)(const ncnn_mat_t);
    size_t (*ncnn_mat_get_cstep)(const ncnn_mat_t);
    void* (*ncnn_mat_get_data)(const ncnn_mat_t);
    // Optional: absent from stripped builds; powersave/big cores then report unavailable. The two
    // halves of ncnn::set_cpu_powersave, which would also change the mode for the whole process:
    // Quesel OCR shares this library, and its threads on slow cores then got the fast cores' kernels.
    const void* (*_ZN4ncnn28get_cpu_thread_affinity_maskEi)(int);  // a CpuSet of ncnn's own
    int (*_ZN4ncnn23set_cpu_thread_affinityERKNS_6CpuSetE)(const void*);
    int (*_ZN4ncnn17get_big_cpu_countEv)();
};

extern Api a;

struct NetHandle {
    ncnn_net_t net = nullptr;
    // Safe option kept on the net when no run is creating an extractor: a run's option points at
    // allocators that die with the run, and Net::clear (at close) asks the layers to destroy
    // their pipelines with the net's option. Leaving the run option there would free through
    // dead allocators.
    ncnn_option_t base = nullptr;
    std::mutex lock;  // guards net_set_option + extractor_create, which mutate the shared net
    int threads = 1;
    std::string input;
    std::vector<std::string> outputs;

    // Destroys the net first and the base option last; Net::clear uses the option.
    ~NetHandle();
};

struct MatGuard {
    ncnn_mat_t mat = nullptr;
    ~MatGuard() { if (mat != nullptr) a.ncnn_mat_destroy(mat); }
};

struct ExtractorGuard {
    ncnn_extractor_t ex = nullptr;
    ~ExtractorGuard() { if (ex != nullptr) a.ncnn_extractor_destroy(ex); }
};

// One forward pass: input Mat, extractor, and either borrowed (per-thread) or owned allocators.
struct Run {
    MatGuard in;
    ExtractorGuard extractor;
    ncnn_allocator_t blobs = nullptr;
    ncnn_allocator_t work = nullptr;
    ncnn_option_t opt = nullptr;
    bool owned = false;

    // The extractor holds Mats allocated from the allocators, so it must go first; the member
    // guards would otherwise run after this body and free the allocators before the extractor.
    ~Run();
};

// Recognition reuses these for every line on the thread. The pools hold the largest line read
// since the scratch was created: a Latin reader (about 100 classes, at most ~400 steps) keeps
// ~0.2 MB, while a CJK reader reaches 10-29 MB (6,600-18,000 classes x 400 steps x 4 bytes).
// classify therefore drops the whole scratch after a line whose output exceeds 4 MiB; the next
// line recreates it. The destructor also runs when a worker thread exits.
struct Scratch {
    ncnn_allocator_t blobs = nullptr;
    ncnn_allocator_t work = nullptr;
    ncnn_option_t opt = nullptr;

    Scratch() = default;
    Scratch(const Scratch&) = delete;
    Scratch& operator=(const Scratch&) = delete;
    ~Scratch();
};

/** Opens libncnn.so ([path] null: by name, then next to this shim) and binds [a]. Throws a Java
 *  UnsatisfiedLinkError through [env] and returns false when a required symbol is missing. */
bool loadApi(JNIEnv* env, const char* path);
// Starts the thread that keeps the OpenMP of the opened libncnn.so alive.
void startOmpAnchor(void* ncnn);

Scratch& threadScratch();

void throwJava(JNIEnv* env, const char* cls, const char* message);
void throwJava(JNIEnv* env, const char* cls, const std::string& message);
std::string utf8(JNIEnv* env, jstring s);

bool prepareInput(JNIEnv* env, Run& run, jfloatArray input, jint c, jint h, jint w);
/** Fills [mat] from [input] with [dims] 1 (w), 2 (h, w) or 3 (c, h, w); false after a Java exception. */
bool prepareMat(JNIEnv* env, MatGuard& mat, jfloatArray input, jint dims, jint c, jint h, jint w);
bool makeExtractor(JNIEnv* env, NetHandle* net, Run& run, jboolean fp16Arith,
                   jboolean fp16Storage, bool reuse);
bool forward(JNIEnv* env, NetHandle* net, Run& run);

/** Copies one output Mat into a new Java float[]; [shape] receives dims, w, h, c, d. */
jfloatArray readOutput(JNIEnv* env, ncnn_mat_t out, jint* shape);

/**
 * Extracts output [indices][i] into [outData][i] with its shape at [outShapes][i * 5]; the number
 * of outputs written, fewer than asked after a Java exception.
 */
jint fillOutputs(JNIEnv* env, NetHandle* net, Run& run, jintArray indices, jobjectArray outData,
                 jintArray outShapes);

/** Looks [value] up in the live-handle registry; null for 0 or an unknown/closed handle. */
NetHandle* acquireHandle(jlong value);

/** Adds a freshly created handle to the live-handle registry. */
void registerHandle(NetHandle* net);

/** Removes [value] from the registry and returns it, or null when it is not a live handle. */
NetHandle* unregisterHandle(jlong value);

/** Drops the calling thread's recognition allocators and option (after a very large line). */
void resetThreadScratch();

namespace detail {

/** Largest of [n] values and whether any was NaN. NEON on arm64, one scalar pass elsewhere. */
inline float blockMax(const float* row, int n, bool* nan) {
#if defined(__aarch64__)
    if (n >= 4) {
        float32x4_t v = vld1q_f32(row);
        uint32x4_t num = vceqq_f32(v, v);
        int k = 4;
        for (; k + 4 <= n; k += 4) {
            const float32x4_t x = vld1q_f32(row + k);
            v = vmaxq_f32(v, x);
            num = vandq_u32(num, vceqq_f32(x, x));
        }
        float32x2_t h = vmax_f32(vget_low_f32(v), vget_high_f32(v));
        float best = vget_lane_f32(vmax_f32(h, vext_f32(h, h, 1)), 0);
        if (vminvq_u32(num) != 0xffffffffu) *nan = true;
        for (; k < n; ++k) {
            if (row[k] != row[k]) *nan = true;
            else if (row[k] > best) best = row[k];
        }
        return best;
    }
#endif
    float best = row[0];
    for (int k = 0; k < n; ++k) {
        if (row[k] != row[k]) *nan = true;
        else if (row[k] > best) best = row[k];
    }
    return best;
}

}  // namespace detail

/**
 * Greedy argmax over one row, exactly the comparison the old Kotlin decoder used: the first
 * maximum wins. The row is read once in 64-value blocks; only the winning block is rescanned,
 * for the first value equal to the maximum. The old NEON path rescanned the whole row from
 * index 0, so this halves the traffic on a long recognizer row. A NaN anywhere falls back to
 * the scalar comparison, which is the old behavior: a NaN at index 0 wins, later ones are
 * ignored.
 */
inline void argmaxRow(const float* row, int classes, jint* bestClass, jfloat* bestScore) {
    constexpr int kBlock = 64;
    float best = row[0];
    int bestStart = 0;
    bool nan = false;
    for (int start = 0; start < classes; start += kBlock) {
        const int end = classes - start < kBlock ? classes : start + kBlock;
        const float block = detail::blockMax(row + start, end - start, &nan);
        if (start == 0 || block > best) {
            best = block;
            bestStart = start;
        }
    }
    if (!nan) {
        int at = bestStart;
        while (row[at] != best) ++at;  // the block holds `best`, so this terminates
        *bestClass = at;
        *bestScore = row[at];  // the exact bits of the first maximum, like the scalar loop
        return;
    }
    int at = 0;
    float score = row[0];
    for (int k = 1; k < classes; ++k) {
        if (row[k] > score) {
            score = row[k];
            at = k;
        }
    }
    *bestClass = at;
    *bestScore = score;
}

}  // namespace qn

#endif  // QUESEL_NCNN_SHIM_H
