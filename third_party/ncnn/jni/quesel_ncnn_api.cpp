// ncnn JNI shim: API binding and the forward-pass helpers used by quesel_ncnn_jni.cpp.

#include "quesel_ncnn_shim.h"

#include <dlfcn.h>
#include <pthread.h>
#include <unistd.h>

#include <cstdint>
#include <cstring>
#include <limits>
#include <new>
#include <set>

namespace qn {

Api a;

namespace {

void* g_lib = nullptr;
bool g_loaded = false;

// JNI callers can keep a handle value after close (or forge one). The registry turns that into
// an IllegalStateException instead of a dereference of freed memory.
std::mutex g_handleMutex;
std::set<NetHandle*> g_handles;

/**
 * Keeps OpenMP alive for the life of the process. libncnn.so links LLVM's OpenMP runtime
 * statically, and a statically linked libomp shuts itself down when the last thread that used it
 * (a "root") exits; the next parallel region then initialises it again and aborts in
 * __kmp_affinity_initialize. The app's pools let idle threads exit after 30 s, so an OCR, a pause
 * and another OCR crashed. One parked thread that registered with OpenMP is a root that never
 * exits, so the runtime is never torn down. omp_get_max_threads registers the calling thread.
 * A runtime without that export (another OpenMP, or none) needs nothing: then no thread starts.
 */
void startOmpAnchor() {
    void* sym = dlsym(g_lib, "omp_get_max_threads");
    if (sym == nullptr) return;
    int (*maxThreads)() = nullptr;
    std::memcpy(&maxThreads, &sym, sizeof(sym));
    pthread_attr_t attr;
    if (pthread_attr_init(&attr) != 0) return;
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    // 256 KB: OpenMP initialisation on some bionic versions is deeper than the old 64 KB left.
    pthread_attr_setstacksize(&attr, 256 * 1024);
    pthread_t thread;
    // If the thread cannot start, OCR still works; only the idle-restart protection is missing.
    static int (*s_register)() = nullptr;  // set once: loadApi runs under NcnnJni's lock
    s_register = maxThreads;
    pthread_create(&thread, &attr, [](void*) -> void* {
        pthread_setname_np(pthread_self(), "ncnn-omp-root");
        s_register();
        for (;;) pause();
    }, nullptr);
    pthread_attr_destroy(&attr);
}

bool resolve(const char* name, void* slot) {
    void* p = dlsym(g_lib, name);
    if (p == nullptr) return false;
    std::memcpy(slot, &p, sizeof(p));
    return true;
}

}  // namespace

bool loadApi(JNIEnv* env, const char* path) {
    if (g_loaded) return true;
    // By name in the app (the APK's native library directory is on the linker's search path);
    // an explicit path for the desktop tests. If the name is not found, look next to this shim:
    // that is where the desktop fixture directory keeps both libraries, and java.library.path
    // (which found the shim) is not a dlopen search path.
    g_lib = path != nullptr && path[0] != '\0' ? dlopen(path, RTLD_NOW | RTLD_LOCAL)
                                               : dlopen("libncnn.so", RTLD_NOW | RTLD_LOCAL);
    if (g_lib == nullptr && (path == nullptr || path[0] == '\0')) {
        Dl_info self{};
        if (dladdr(static_cast<void*>(&g_lib), &self) != 0 && self.dli_fname != nullptr) {
            std::string sibling(self.dli_fname);
            const size_t slash = sibling.find_last_of('/');
            sibling.resize(slash == std::string::npos ? 0 : slash + 1);
            sibling += "libncnn.so";
            g_lib = dlopen(sibling.c_str(), RTLD_NOW | RTLD_LOCAL);
        }
    }
    if (g_lib == nullptr) {
        const char* reason = dlerror();
        throwJava(env, "java/lang/UnsatisfiedLinkError",
                  std::string("could not load libncnn.so: ") + (reason != nullptr ? reason : "unknown"));
        return false;
    }
    const char* missing = nullptr;
#define NEED(field)                                                              \
    do {                                                                         \
        if (!resolve(#field, reinterpret_cast<void*>(&a.field))) missing = #field; \
    } while (0)
#define OPTIONAL(field)                                                          \
    do {                                                                         \
        resolve(#field, reinterpret_cast<void*>(&a.field));                      \
    } while (0)
    NEED(ncnn_allocator_create_pool_allocator);
    NEED(ncnn_allocator_create_unlocked_pool_allocator);
    NEED(ncnn_allocator_destroy);
    NEED(ncnn_option_create);
    NEED(ncnn_option_destroy);
    NEED(ncnn_option_set_num_threads);
    NEED(ncnn_option_set_blob_allocator);
    NEED(ncnn_option_set_workspace_allocator);
    NEED(ncnn_option_set_use_fp16_arithmetic);
    NEED(ncnn_option_set_use_fp16_storage);
    NEED(ncnn_option_set_use_fp16_packed);
    NEED(ncnn_option_set_use_local_pool_allocator);
    NEED(ncnn_net_create);
    NEED(ncnn_net_destroy);
    NEED(ncnn_net_set_option);
    NEED(ncnn_net_load_param);
    NEED(ncnn_net_load_param_memory);
    NEED(ncnn_net_load_model);
    NEED(ncnn_net_get_input_name);
    NEED(ncnn_net_get_output_count);
    NEED(ncnn_net_get_output_name);
    NEED(ncnn_extractor_create);
    NEED(ncnn_extractor_destroy);
    NEED(ncnn_extractor_input);
    NEED(ncnn_extractor_extract);
    NEED(ncnn_mat_create_1d);
    NEED(ncnn_mat_create_2d);
    NEED(ncnn_mat_create_3d);
    NEED(ncnn_mat_destroy);
    NEED(ncnn_mat_get_dims);
    NEED(ncnn_mat_get_w);
    NEED(ncnn_mat_get_h);
    NEED(ncnn_mat_get_c);
    NEED(ncnn_mat_get_cstep);
    NEED(ncnn_mat_get_data);
    OPTIONAL(_ZN4ncnn17set_cpu_powersaveEi);
    OPTIONAL(_ZN4ncnn17get_big_cpu_countEv);
#undef NEED
#undef OPTIONAL
    if (missing != nullptr) {
        throwJava(env, "java/lang/UnsatisfiedLinkError",
                  std::string("libncnn.so does not export ") + missing);
        return false;
    }
    startOmpAnchor();
    g_loaded = true;
    return true;
}

Run::~Run() {
    // Members are destroyed after this body, last declared first, which would free the
    // allocators before the extractor and the input Mat that depend on them. Do it here.
    if (extractor.ex != nullptr) {
        a.ncnn_extractor_destroy(extractor.ex);
        extractor.ex = nullptr;
    }
    if (in.mat != nullptr) {
        a.ncnn_mat_destroy(in.mat);
        in.mat = nullptr;
    }
    if (!owned) return;
    if (opt != nullptr) a.ncnn_option_destroy(opt);
    if (blobs != nullptr) a.ncnn_allocator_destroy(blobs);
    if (work != nullptr) a.ncnn_allocator_destroy(work);
}

Scratch::~Scratch() {
    if (opt != nullptr) a.ncnn_option_destroy(opt);
    if (blobs != nullptr) a.ncnn_allocator_destroy(blobs);
    if (work != nullptr) a.ncnn_allocator_destroy(work);
}

void throwJava(JNIEnv* env, const char* cls, const char* message) {
    quesel_jni::throwJava(env, cls, message);
}

void throwJava(JNIEnv* env, const char* cls, const std::string& message) {
    quesel_jni::throwJava(env, cls, message);
}

std::string utf8(JNIEnv* env, jstring s) {
    return quesel_jni::toUtf8(env, s);  // proper UTF-8, not JNI's modified UTF-8
}

NetHandle::~NetHandle() {
    if (net != nullptr) a.ncnn_net_destroy(net);  // may read the option, so it goes first
    if (base != nullptr) a.ncnn_option_destroy(base);
}

void registerHandle(NetHandle* net) {
    std::lock_guard<std::mutex> lock(g_handleMutex);
    g_handles.insert(net);
}

NetHandle* acquireHandle(jlong value) {
    if (value == 0) return nullptr;
    auto* net = reinterpret_cast<NetHandle*>(static_cast<intptr_t>(value));
    std::lock_guard<std::mutex> lock(g_handleMutex);
    return g_handles.count(net) != 0 ? net : nullptr;
}

NetHandle* unregisterHandle(jlong value) {
    if (value == 0) return nullptr;
    auto* net = reinterpret_cast<NetHandle*>(static_cast<intptr_t>(value));
    std::lock_guard<std::mutex> lock(g_handleMutex);
    return g_handles.erase(net) != 0 ? net : nullptr;
}

void resetThreadScratch() {
    Scratch& s = threadScratch();  // the run and its extractor are already destroyed
    if (s.opt != nullptr) {
        a.ncnn_option_destroy(s.opt);
        s.opt = nullptr;
    }
    if (s.blobs != nullptr) {
        a.ncnn_allocator_destroy(s.blobs);
        s.blobs = nullptr;
    }
    if (s.work != nullptr) {
        a.ncnn_allocator_destroy(s.work);
        s.work = nullptr;
    }
}

Scratch& threadScratch() {
    // Never destroyed: one small allocator pair and option per worker thread for the process
    // lifetime, which is the point of reusing them across lines.
    static thread_local Scratch s;
    if (s.opt == nullptr) {
        s.blobs = a.ncnn_allocator_create_unlocked_pool_allocator();
        s.work = a.ncnn_allocator_create_pool_allocator();
        s.opt = a.ncnn_option_create();
    }
    return s;
}

namespace {

void configure(ncnn_option_t opt, int threads, bool fp16Arith, bool fp16Storage,
               ncnn_allocator_t blobs, ncnn_allocator_t work) {
    a.ncnn_option_set_num_threads(opt, threads);
    // fp16 arithmetic is 5x faster line reading on ARMv8.2 and same text in tests; phones
    // without fp16 hardware ignore it.
    a.ncnn_option_set_use_fp16_arithmetic(opt, fp16Arith ? 1 : 0);
    a.ncnn_option_set_use_fp16_storage(opt, fp16Storage ? 1 : 0);
    a.ncnn_option_set_use_fp16_packed(opt, fp16Storage ? 1 : 0);
    a.ncnn_option_set_use_local_pool_allocator(opt, 0);
    a.ncnn_option_set_blob_allocator(opt, blobs);
    a.ncnn_option_set_workspace_allocator(opt, work);
}

struct RestoreBaseOption {
    NetHandle* net;
    ~RestoreBaseOption() { a.ncnn_net_set_option(net->net, net->base); }
};

}  // namespace

bool makeExtractor(JNIEnv* env, NetHandle* net, Run& run, jboolean fp16Arith, jboolean fp16Storage,
                   bool reuse) {
    if (reuse) {
        Scratch& s = threadScratch();
        run.blobs = s.blobs;
        run.work = s.work;
        run.opt = s.opt;
    } else {
        run.blobs = a.ncnn_allocator_create_unlocked_pool_allocator();
        run.work = a.ncnn_allocator_create_pool_allocator();
        run.opt = a.ncnn_option_create();
        run.owned = true;
    }
    if (run.blobs == nullptr || run.work == nullptr || run.opt == nullptr) {
        throwJava(env, "java/lang/OutOfMemoryError", "ncnn allocators");
        return false;
    }
    configure(run.opt, net->threads, fp16Arith != JNI_FALSE, fp16Storage != JNI_FALSE,
              run.blobs, run.work);
    {
        // An extractor takes the network's option when it is created; the C API cannot set it on
        // the extractor afterwards, so the short option swap is the only shared state. Restore
        // the safe option immediately: the extractor has its own copy now, and nothing else may
        // keep pointers to allocators that die with this run.
        std::lock_guard<std::mutex> lock(net->lock);
        a.ncnn_net_set_option(net->net, run.opt);
        // Restores the safe option on every exit, including an exception from extractor_create.
        RestoreBaseOption restore{net};
        run.extractor.ex = a.ncnn_extractor_create(net->net);
    }
    if (run.extractor.ex == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "ncnn extractor creation failed");
        return false;
    }
    return true;
}

bool prepareInput(JNIEnv* env, Run& run, jfloatArray input, jint c, jint h, jint w) {
    return prepareMat(env, run.in, input, 3, c, h, w);
}

bool prepareMat(JNIEnv* env, MatGuard& mat, jfloatArray input, jint dims, jint c, jint h, jint w) {
    if (input == nullptr) {
        throwJava(env, "java/lang/NullPointerException", "ncnn input");
        return false;
    }
    if (dims < 3) c = 1;
    if (dims < 2) h = 1;
    const jlong plane = static_cast<jlong>(w) * h;
    const jlong length = env->GetArrayLength(input);
    // Divide instead of multiplying plane * c so an adversarial shape cannot wrap jlong.
    if (dims < 1 || dims > 3 || c <= 0 || h <= 0 || w <= 0 || plane > length / c) {
        throwJava(env, "java/lang/IllegalArgumentException", "ncnn input shape does not match the tensor");
        return false;
    }
    mat.mat = dims == 1 ? a.ncnn_mat_create_1d(w, nullptr)
            : dims == 2 ? a.ncnn_mat_create_2d(w, h, nullptr)
            : a.ncnn_mat_create_3d(w, h, c, nullptr);
    if (mat.mat == nullptr) {
        throwJava(env, "java/lang/OutOfMemoryError", "ncnn input mat");
        return false;
    }
    jfloat* src = env->GetFloatArrayElements(input, nullptr);
    if (src == nullptr) return false;
    float* dst = static_cast<float*>(a.ncnn_mat_get_data(mat.mat));
    // 1D and 2D Mats are one contiguous plane; only 3D Mats pad each channel (cstep).
    const size_t cstep = dims == 3 ? a.ncnn_mat_get_cstep(mat.mat) : static_cast<size_t>(plane);
    if (cstep < static_cast<size_t>(plane)) {
        env->ReleaseFloatArrayElements(input, src, JNI_ABORT);
        throwJava(env, "java/lang/IllegalStateException", "ncnn input mat has an unexpected stride");
        return false;
    }
    // ncnn pads each channel to 16 bytes; zero only that tail so packed SIMD reads never see
    // whatever the allocator last held there. The planar copy overwrites the rest anyway.
    for (jint ch = 0; ch < c; ++ch) {
        float* planeDst = dst + static_cast<size_t>(ch) * cstep;
        std::memcpy(planeDst, src + static_cast<size_t>(ch) * plane, static_cast<size_t>(plane) * sizeof(float));
        std::memset(planeDst + plane, 0, (cstep - static_cast<size_t>(plane)) * sizeof(float));
    }
    env->ReleaseFloatArrayElements(input, src, JNI_ABORT);
    return true;
}

bool forward(JNIEnv* env, NetHandle* net, Run& run) {
    if (a.ncnn_extractor_input(run.extractor.ex, net->input.c_str(), run.in.mat) != 0) {
        throwJava(env, "java/io/IOException", "ncnn input failed");
        return false;
    }
    return true;
}

// For dims >= 3 the channels are padded (cstep), so they are copied plane by plane like ncnn's
// own layout. Shapes carry [dims, w, h, c, d].
jfloatArray readOutput(JNIEnv* env, ncnn_mat_t out, jint* shape) {
    const int dims = a.ncnn_mat_get_dims(out);
    const int w = a.ncnn_mat_get_w(out);
    const int h = a.ncnn_mat_get_h(out);
    const int c = a.ncnn_mat_get_c(out);
    shape[0] = dims;
    shape[1] = w;
    shape[2] = h;
    shape[3] = c;
    shape[4] = 0;
    // Compute the element count in 64 bits: c*h*w of a wide recognizer output can pass 2^31 on
    // paper, and the signed int product would wrap before NewFloatArray ever sees it.
    const int64_t elements = dims >= 3
        ? static_cast<int64_t>(c) * h * w
        : dims == 2 ? static_cast<int64_t>(h) * w : static_cast<int64_t>(w);
    if (elements < 0 || elements > static_cast<int64_t>(std::numeric_limits<jsize>::max())) {
        throwJava(env, "java/lang/IllegalStateException", "ncnn output is too large");
        return nullptr;
    }
    const float* data = static_cast<const float*>(a.ncnn_mat_get_data(out));
    if (data == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "ncnn output has no data");
        return nullptr;
    }
    const jsize length = static_cast<jsize>(elements);
    jfloatArray array = env->NewFloatArray(length);
    if (array == nullptr) return nullptr;
    jfloat* dst = env->GetFloatArrayElements(array, nullptr);
    if (dst == nullptr) {
        env->DeleteLocalRef(array);
        return nullptr;
    }
    if (dims >= 3) {
        const size_t cstep = a.ncnn_mat_get_cstep(out);
        const size_t plane = static_cast<size_t>(w) * h;
        for (int ch = 0; ch < c; ++ch) {
            std::memcpy(dst + static_cast<size_t>(ch) * plane, data + ch * cstep,
                        plane * sizeof(float));
        }
    } else {
        std::memcpy(dst, data, static_cast<size_t>(length) * sizeof(float));
    }
    env->ReleaseFloatArrayElements(array, dst, 0);
    return array;
}

}  // namespace qn
