// Shared declarations of the ncnn JNI shim (quesel_ncnn_jni.cpp + quesel_ncnn_api.cpp).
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
#include <mutex>
#include <string>
#include <vector>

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
    int (*ncnn_net_load_model)(ncnn_net_t, const char*);
    const char* (*ncnn_net_get_input_name)(const ncnn_net_t, int);
    int (*ncnn_net_get_output_count)(const ncnn_net_t);
    const char* (*ncnn_net_get_output_name)(const ncnn_net_t, int);
    ncnn_extractor_t (*ncnn_extractor_create)(ncnn_net_t);
    void (*ncnn_extractor_destroy)(ncnn_extractor_t);
    int (*ncnn_extractor_input)(ncnn_extractor_t, const char*, const ncnn_mat_t);
    int (*ncnn_extractor_extract)(ncnn_extractor_t, const char*, ncnn_mat_t*);
    ncnn_mat_t (*ncnn_mat_create_3d)(int, int, int, ncnn_allocator_t);
    void (*ncnn_mat_destroy)(ncnn_mat_t);
    int (*ncnn_mat_get_dims)(const ncnn_mat_t);
    int (*ncnn_mat_get_w)(const ncnn_mat_t);
    int (*ncnn_mat_get_h)(const ncnn_mat_t);
    int (*ncnn_mat_get_c)(const ncnn_mat_t);
    size_t (*ncnn_mat_get_cstep)(const ncnn_mat_t);
    void* (*ncnn_mat_get_data)(const ncnn_mat_t);
    // Optional: absent from stripped builds; powersave/big cores then report unavailable.
    void (*_ZN4ncnn17set_cpu_powersaveEi)(int);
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

Scratch& threadScratch();

void throwJava(JNIEnv* env, const char* cls, const char* message);
void throwJava(JNIEnv* env, const char* cls, const std::string& message);
std::string utf8(JNIEnv* env, jstring s);

bool prepareInput(JNIEnv* env, Run& run, jfloatArray input, jint c, jint h, jint w);
bool makeExtractor(JNIEnv* env, NetHandle* net, Run& run, jboolean fp16Arith,
                   jboolean fp16Storage, bool reuse);
bool forward(JNIEnv* env, NetHandle* net, Run& run);

/** Copies one output Mat into a new Java float[]; [shape] receives dims, w, h, c, d. */
jfloatArray readOutput(JNIEnv* env, ncnn_mat_t out, jint* shape);

/** Looks [value] up in the live-handle registry; null for 0 or an unknown/closed handle. */
NetHandle* acquireHandle(jlong value);

/** Adds a freshly created handle to the live-handle registry. */
void registerHandle(NetHandle* net);

/** Removes [value] from the registry and returns it, or null when it is not a live handle. */
NetHandle* unregisterHandle(jlong value);

/** Drops the calling thread's recognition allocators and option (after a very large line). */
void resetThreadScratch();

/** Greedy argmax over one row, exactly the comparison the old Kotlin decoder used. */
void argmaxRow(const float* row, int classes, jint* bestClass, jfloat* bestScore);

}  // namespace qn

#endif  // QUESEL_NCNN_SHIM_H
