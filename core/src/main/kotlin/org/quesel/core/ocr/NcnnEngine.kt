package org.quesel.core.ocr

/**
 * Text recognition engine: Tencent ncnn (BSD-3-Clause), bundled as the official prebuilt
 * `libncnn.so` and called through Quesel's small JNI shim ([NcnnJni]). Pre- and post-processing
 * stay in Kotlin ([OcrNet]).
 */
object Ncnn {
    /** Hands the freed buffers of a full-screen read back to the system (bionic M_PURGE). */
    fun purge() {
        // Purging is best effort: a missing native library must never fail a read.
        try {
            NcnnJni.ensureLoaded()
        } catch (e: UnsatisfiedLinkError) {
            return
        }
        NcnnJni.purge()
    }
}
