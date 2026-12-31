package org.quesel.core.queselocr

import java.io.File
import java.nio.ByteBuffer
import java.util.function.BooleanSupplier
import org.quesel.core.ocr.NativeLoad

/** The six JNI operations [QueselOcrEngine] needs; the production binding is [QueselOcrJni]. */
internal interface QueselOcrBackend {
    fun create(profilePath: String, modelRoot: String, recWorkers: Int, bigCores: Int): Long
    /** Null when [cancelled] ended the run. */
    fun runArgb(handle: Long, argb: IntArray, width: Int, height: Int, stridePixels: Int, cancelled: BooleanSupplier?): ByteArray?
    fun runRgba(handle: Long, rgba: ByteBuffer, width: Int, height: Int, strideBytes: Int): ByteArray
    fun reinit(handle: Long)
    fun trim(handle: Long)
    fun destroy(handle: Long)
}

/**
 * JNI binding of libquesel_ocr.so (third_party/quesel-ocr-jni). In the app the library is loaded
 * by name and pulls the packaged libncnn.so through its DT_NEEDED entry; the desktop core
 * tests load the host-built shim and host libncnn.so from the fixture directory. Native
 * method names are part of the JNI ABI: keep them in sync with the C++ file and the ProGuard
 * rules.
 */
internal object QueselOcrJni : QueselOcrBackend {
    @Volatile private var loaded = false
    private var failure: UnsatisfiedLinkError? = null

    /** Loads the Android shim together with the packaged libncnn.so. */
    fun ensureLoaded() = synchronized(NativeLoad) {
        if (loaded) return@synchronized
        failure?.let { throw it }
        try {
            System.loadLibrary("quesel_ocr")
        } catch (e: UnsatisfiedLinkError) {
            failure = e
            throw e
        }
        loaded = true
    }

    /** Loads the host shim; its $ORIGIN rpath finds libncnn.so beside it. */
    fun ensureLoaded(shim: File, ncnn: File) = synchronized(NativeLoad) {
        if (loaded) return@synchronized
        failure?.let { throw it }
        try {
            try {
                System.load(shim.absolutePath)
            } catch (e: UnsatisfiedLinkError) {
                // Fallback for a shim without an rpath entry: load its ncnn first.
                System.load(ncnn.absolutePath)
                System.load(shim.absolutePath)
            }
        } catch (e: UnsatisfiedLinkError) {
            failure = e
            throw e
        }
        loaded = true
    }

    val isLoaded: Boolean get() = loaded

    @JvmStatic external fun createNative(
        profilePath: String, modelRoot: String, recWorkers: Int, bigCores: Int,
    ): Long

    @JvmStatic external fun runArgbNative(
        handle: Long, argb: IntArray, width: Int, height: Int, stridePixels: Int, cancelled: BooleanSupplier?,
    ): ByteArray?

    @JvmStatic external fun runRgbaNative(
        handle: Long, rgba: ByteBuffer, width: Int, height: Int, strideBytes: Int,
    ): ByteArray

    @JvmStatic external fun reinitNative(handle: Long)

    @JvmStatic external fun trimNative(handle: Long)

    @JvmStatic external fun destroyNative(handle: Long)

    override fun create(profilePath: String, modelRoot: String, recWorkers: Int, bigCores: Int): Long =
        createNative(profilePath, modelRoot, recWorkers, bigCores)

    override fun runArgb(handle: Long, argb: IntArray, width: Int, height: Int, stridePixels: Int, cancelled: BooleanSupplier?): ByteArray? =
        runArgbNative(handle, argb, width, height, stridePixels, cancelled)

    override fun runRgba(handle: Long, rgba: ByteBuffer, width: Int, height: Int, strideBytes: Int): ByteArray =
        runRgbaNative(handle, rgba, width, height, strideBytes)

    override fun reinit(handle: Long) = reinitNative(handle)

    override fun trim(handle: Long) = trimNative(handle)

    override fun destroy(handle: Long) = destroyNative(handle)
}
