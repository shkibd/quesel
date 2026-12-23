package org.quesel.core.ocr

import java.io.File

/**
 * JNI binding of ncnn's C API, backed by libquesel_ncnn.so (third_party/ncnn/jni), which is
 * built next to the pinned libncnn.so. The shim opens libncnn.so itself: in the app from the
 * APK's native library directory ([ensureLoaded]), on the desktop from the fixture directory
 * ([ensureLoaded] with paths). Native method names are part of the JNI ABI; keep them in sync
 * with the C++ file and with the ProGuard keep rules.
 */
object NcnnJni {
    @Volatile private var loaded = false
    private var failure: UnsatisfiedLinkError? = null

    /** Loads the Android shim together with the packaged libncnn.so. */
    fun ensureLoaded() = synchronized(NativeLoad) {
        if (loaded) return@synchronized
        failure?.let { throw it }
        try {
            System.loadLibrary("quesel_ncnn")
            load(null)
        } catch (e: UnsatisfiedLinkError) {
            failure = e
            throw e
        }
        loaded = true
    }

    /** Loads the host-built shim and points it at the desktop fixture libncnn.so. */
    fun ensureLoaded(shim: File, ncnn: File) = synchronized(NativeLoad) {
        if (loaded) return@synchronized
        failure?.let { throw it }
        try {
            System.load(shim.absolutePath)
            load(ncnn.absolutePath)
        } catch (e: UnsatisfiedLinkError) {
            failure = e
            throw e
        }
        loaded = true
    }

    val isLoaded: Boolean get() = loaded

    /** Opens libncnn.so ([lib] null: by name from the native library directory) and binds it. */
    @JvmStatic external fun load(lib: String?)

    /** Creates a network; returns 0 when the param/bin could not be loaded. */
    @JvmStatic external fun netCreate(
        param: String, bin: String, threads: Int, fp16Arith: Boolean, fp16Storage: Boolean,
    ): Long

    /**
     * Creates a network from param text held in memory (no file is read or written) and a bin
     * file; returns 0 when it could not be loaded.
     */
    @JvmStatic external fun netCreateFromMemory(
        param: ByteArray, bin: String, threads: Int, fp16Arith: Boolean, fp16Storage: Boolean,
    ): Long

    @JvmStatic external fun netOutputNames(handle: Long): Array<String>

    @JvmStatic external fun netDestroy(handle: Long)

    /**
     * One forward pass, writing output [outIndices] into [data] and [shapes] (five ints per
     * output: dims, w, h, c, d). Returns the number of outputs written.
     */
    @JvmStatic external fun run(
        handle: Long, input: FloatArray, c: Int, h: Int, w: Int,
        fp16Arith: Boolean, fp16Storage: Boolean,
        outIndices: IntArray, data: Array<FloatArray?>, shapes: IntArray,
    ): Int

    /**
     * One forward pass with several named inputs; [inShapes] holds four ints per input (dims, c,
     * h, w; dims 1 uses w only, dims 2 h and w). Outputs as in [run].
     */
    @JvmStatic external fun runInputs(
        handle: Long, inNames: Array<String>, inputs: Array<FloatArray>, inShapes: IntArray,
        fp16Arith: Boolean, fp16Storage: Boolean,
        outIndices: IntArray, data: Array<FloatArray?>, shapes: IntArray,
    ): Int

    /**
     * Forward and CTC greedy argmax in native code. Returns the number of steps, or -steps when
     * [ids]/[scores] are smaller than the output (grow them and call again).
     */
    @JvmStatic external fun classify(
        handle: Long, input: FloatArray, c: Int, h: Int, w: Int,
        fp16Arith: Boolean, fp16Storage: Boolean,
        ids: IntArray, scores: FloatArray,
    ): Int

    @JvmStatic external fun powersave(mode: Int)

    @JvmStatic external fun bigCores(): Int

    @JvmStatic external fun purge()
}
