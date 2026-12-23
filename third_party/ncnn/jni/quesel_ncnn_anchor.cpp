// The parked thread that keeps ncnn's OpenMP alive (see startOmpAnchor).

#include "quesel_ncnn_shim.h"

#include <dlfcn.h>
#include <pthread.h>
#include <semaphore.h>
#include <unistd.h>

#include <cerrno>
#include <cstring>

namespace qn {

/**
 * Keeps OpenMP alive for the life of the process. libncnn.so links LLVM's OpenMP runtime
 * statically, and a statically linked libomp shuts itself down when the last thread that used it
 * (a "root") exits; the next parallel region then initialises it again and aborts in
 * __kmp_affinity_initialize. The app's pools let idle threads exit after 30 s, so an OCR, a pause
 * and another OCR crashed. One parked thread that registered with OpenMP is a root that never
 * exits, so the runtime is never torn down. omp_get_max_threads registers the calling thread.
 * A runtime without that export (another OpenMP, or none) needs nothing: then no thread starts.
 *
 * Returns only when OpenMP is initialised. That initialisation holds OpenMP's lock while it takes
 * the loader's (a dlsym), and libquesel_ocr.so takes them the other way round: OpenCV's constructor
 * calls OpenMP inside dlopen. Side by side, both hung for good with the loader's lock held, and
 * every later screenshot with them (its buffer loads the graphics driver's library). NativeLoad
 * keeps the two libraries apart; without this wait its lock would be let go too early.
 */
void startOmpAnchor(void* ncnn) {
    void* sym = dlsym(ncnn, "omp_get_max_threads");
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
    static int (*s_register)() = nullptr;  // set once: loadApi runs under NativeLoad's lock
    s_register = maxThreads;
    static sem_t s_registered;  // static: the parked thread outlives this call
    const bool wait = sem_init(&s_registered, 0, 0) == 0;
    const int created = pthread_create(&thread, &attr, [](void*) -> void* {
        pthread_setname_np(pthread_self(), "ncnn-omp-root");
        s_register();
        sem_post(&s_registered);
        for (;;) pause();
    }, nullptr);
    pthread_attr_destroy(&attr);
    if (created == 0 && wait) while (sem_wait(&s_registered) != 0 && errno == EINTR) {}
}

}  // namespace qn
