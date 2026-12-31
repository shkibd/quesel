package org.quesel.core.queselocr

import java.io.File
import java.nio.ByteBuffer
import java.util.function.BooleanSupplier

/**
 * Test-only JNI class for the host exact-parity build (tools/quesel_ocr_jni_host.sh
 * <fixture-dir>/system/libquesel_ocr.so). That shim is compiled with
 * QUESEL_OCR_JNI_CLASS=org/quesel/core/queselocr/QueselOcrSystemJni and links the
 * system OpenCV, so both host builds can be loaded in one test JVM.
 */
internal object QueselOcrSystemJni : QueselOcrBackend {
    @Volatile private var loaded = false

    @Synchronized
    fun ensureLoaded(shim: File) {
        if (loaded) return
        System.load(shim.absolutePath)
        loaded = true
    }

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
