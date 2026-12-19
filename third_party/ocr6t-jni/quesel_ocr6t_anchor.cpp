// Keeps libncnn.so's statically linked LLVM OpenMP runtime alive for the whole process.
//
// libncnn.so is built with OpenMP linked statically (the APK ships no libomp), and LLVM's
// libomp tears itself down when the last thread that used it (a "root") exits; the next
// parallel region then aborts in __kmp_affinity_initialize. Quesel's worker pools let idle
// threads exit after 30 s, so an OCR, a pause and another OCR crashed. This parked thread calls
// into the same runtime once (omp_get_max_threads registers the calling thread as a root) and
// then sleeps forever. It uses libncnn.so's exported symbol; if another build lacks OpenMP,
// the weak reference is null and the library still loads.
//
// It is started from JNI_OnLoad, never from a static constructor: constructors run inside
// dlopen with the loader lock held, OpenCV's own constructor initialises OpenMP there, and a
// second thread initialising OpenMP at the same time waits for the loader lock while holding
// OpenMP's init lock: the app hung for good on the first load (seen on a Galaxy A12).
#include <pthread.h>
#include <unistd.h>

extern "C" int omp_get_max_threads(void) __attribute__((weak));

namespace {

int (*g_register_thread)() = nullptr;

}  // namespace

/** Starts the parked thread; JNI_OnLoad calls it once, after dlopen has returned. */
void quesel_ocr6t_start_omp_anchor() {
    if (omp_get_max_threads == nullptr) return;
    pthread_attr_t attr;
    if (pthread_attr_init(&attr) != 0) return;
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    // 256 KB: OpenMP initialisation on some bionic versions is deeper than 64 KB leaves.
    pthread_attr_setstacksize(&attr, 256 * 1024);
    g_register_thread = omp_get_max_threads;
    pthread_t thread;
    const int created = pthread_create(&thread, &attr, [](void*) -> void* {
            pthread_setname_np(pthread_self(), "ncnn-omp-root");
            if (g_register_thread != nullptr) g_register_thread();
            for (;;) pause();
        }, nullptr);
    pthread_attr_destroy(&attr);
    // If the thread could not start, OCR still works; only idle-restart protection is gone.
    (void)created;
}
