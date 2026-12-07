package org.quesel.core.ocr

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * Text recognition engine: Tencent ncnn (BSD-3-Clause), bundled as the official prebuilt
 * `libncnn.so`. It runs the networks on the CPU (NEON, several threads). Called through its C
 * API with JNA, so the app has no native code of its own. Pre- and post-processing stay in Kotlin
 * ([OcrNet]).
 */
@Suppress("FunctionName")
interface NcnnLib : Library {
    fun ncnn_option_create(): Pointer
    fun ncnn_option_destroy(opt: Pointer)
    fun ncnn_option_set_num_threads(opt: Pointer, n: Int)
    fun ncnn_option_set_use_fp16_arithmetic(opt: Pointer, enable: Int)
    fun ncnn_option_set_use_local_pool_allocator(opt: Pointer, enable: Int)
    fun ncnn_option_set_use_fp16_storage(opt: Pointer, enable: Int)
    fun ncnn_option_set_use_fp16_packed(opt: Pointer, enable: Int)
    fun ncnn_option_set_blob_allocator(opt: Pointer, allocator: Pointer)
    fun ncnn_option_set_workspace_allocator(opt: Pointer, allocator: Pointer)
    fun ncnn_allocator_create_pool_allocator(): Pointer
    fun ncnn_allocator_create_unlocked_pool_allocator(): Pointer
    fun ncnn_allocator_destroy(allocator: Pointer)
    fun ncnn_net_create(): Pointer
    fun ncnn_net_destroy(net: Pointer)
    fun ncnn_net_set_option(net: Pointer, opt: Pointer)
    fun ncnn_net_load_param(net: Pointer, path: String): Int
    fun ncnn_net_load_model(net: Pointer, path: String): Int
    fun ncnn_net_get_input_name(net: Pointer, i: Int): String
    fun ncnn_net_get_output_name(net: Pointer, i: Int): String
    fun ncnn_net_get_output_count(net: Pointer): Int
    fun ncnn_extractor_create(net: Pointer): Pointer
    fun ncnn_extractor_destroy(ex: Pointer)
    fun ncnn_extractor_input(ex: Pointer, name: String, mat: Pointer): Int
    fun ncnn_extractor_extract(ex: Pointer, name: String, mat: PointerByReference): Int
    fun ncnn_mat_create_3d(w: Int, h: Int, c: Int, allocator: Pointer?): Pointer
    fun ncnn_mat_destroy(mat: Pointer)
    fun ncnn_mat_get_dims(mat: Pointer): Int
    fun ncnn_mat_get_w(mat: Pointer): Int
    fun ncnn_mat_get_h(mat: Pointer): Int
    fun ncnn_mat_get_c(mat: Pointer): Int
    fun ncnn_mat_get_cstep(mat: Pointer): NativeLong
    fun ncnn_mat_get_data(mat: Pointer): Pointer
}

object Ncnn {
    val lib: NcnnLib by lazy { Native.load("ncnn", NcnnLib::class.java) }

    private val mallopt by lazy { runCatching { com.sun.jna.NativeLibrary.getInstance("c").getFunction("mallopt") }.getOrNull() }

    /** Hands the freed buffers of a full-screen read back to the system (bionic M_PURGE). */
    fun purge() { runCatching { mallopt?.invokeInt(arrayOf(-101, 0)) } }
}

/**
 * One network ([param] + [bin]) running on the CPU with [threads] threads. Safe to call from
 * several threads: each run has its own extractor.
 */
class NcnnNet(param: File, bin: File, private val threads: Int) : OcrNet, Closeable {
    private val lib = Ncnn.lib
    private val net = lib.ncnn_net_create()
    private val inName: String
    /** Every output the network exposes, in ncnn's order (object detectors have one per head). */
    val outputs: List<String>

    private fun options(): Pointer {
        val opt = lib.ncnn_option_create()
        lib.ncnn_option_set_num_threads(opt, threads)
        // fp16 arithmetic on ARMv8.2 cores: 5x faster line reading than fp16 storage alone (which
        // converts back and forth) and 2x faster than fp32, same text in the tests. Phones
        // without fp16 hardware (ARMv8.0) run fp32 either way.
        lib.ncnn_option_set_use_fp16_arithmetic(opt, if (fp16Arith) 1 else 0)
        lib.ncnn_option_set_use_fp16_storage(opt, if (fp16Storage) 1 else 0)
        lib.ncnn_option_set_use_fp16_packed(opt, if (fp16Storage) 1 else 0)
        return opt
    }

    init {
        val opt = options()
        lib.ncnn_option_set_use_local_pool_allocator(opt, 0) // per-run pools instead, see run()
        lib.ncnn_net_set_option(net, opt)
        lib.ncnn_option_destroy(opt)
        if (lib.ncnn_net_load_param(net, param.path) != 0 || lib.ncnn_net_load_model(net, bin.path) != 0) {
            lib.ncnn_net_destroy(net)
            throw IOException("Could not load ${param.name}")
        }
        inName = lib.ncnn_net_get_input_name(net, 0)
        val count = lib.ncnn_net_get_output_count(net)
        if (count <= 0) { lib.ncnn_net_destroy(net); throw IOException("${param.name} has no output") }
        outputs = (0 until count).map { lib.ncnn_net_get_output_name(net, it) }
    }

    /** Runs the network and reads its first output (the OCR models have exactly one). */
    override fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray> = timed { forward(input, shape, outputs.take(1)) }.first()

    /** Runs the network and reads every output (detectors have a class and a box tensor per feature level). */
    fun runAll(input: FloatArray, shape: IntArray): List<Pair<FloatArray, IntArray>> = timed { forward(input, shape, outputs) }

    private inline fun <T> timed(f: () -> T): T {
        val t0 = System.nanoTime()
        try { return f() } finally { nanos.addAndGet(System.nanoTime() - t0); calls.incrementAndGet() }
    }

    /** Time spent in [run] (debug traces). */
    val nanos = java.util.concurrent.atomic.AtomicLong()
    val calls = java.util.concurrent.atomic.AtomicInteger()
    val extractNanos = java.util.concurrent.atomic.AtomicLong()
    fun stats(): String { val s = "${calls.get()} calls, ${nanos.get() / 1_000_000} ms in run, ${extractNanos.get() / 1_000_000} ms in ncnn"
        calls.set(0); nanos.set(0); extractNanos.set(0); return s }

    private fun forward(input: FloatArray, shape: IntArray, names: List<String>): List<Pair<FloatArray, IntArray>> {
        val c = shape[1]; val h = shape[2]; val w = shape[3]
        val inMat = lib.ncnn_mat_create_3d(w, h, c, null)
        // Buffers are pooled within one run and freed after it: the network's own pools would keep
        // the peak of a full-screen detection (~450 MB) for as long as it stays loaded. An
        // extractor takes the network's options when it is created (the C API cannot set them on
        // the extractor), hence the lock.
        val blobs = lib.ncnn_allocator_create_unlocked_pool_allocator()
        val work = lib.ncnn_allocator_create_pool_allocator()
        val opt = options()
        lib.ncnn_option_set_use_local_pool_allocator(opt, 0)
        lib.ncnn_option_set_blob_allocator(opt, blobs)
        lib.ncnn_option_set_workspace_allocator(opt, work)
        val ex = synchronized(this) { lib.ncnn_net_set_option(net, opt); lib.ncnn_extractor_create(net) }
        lib.ncnn_option_destroy(opt)
        try {
            // ncnn pads every channel to 16 bytes (cstep); copy plane by plane.
            val data = lib.ncnn_mat_get_data(inMat)
            val cstep = lib.ncnn_mat_get_cstep(inMat).toLong()
            val plane = w * h
            for (ch in 0 until c) data.write(ch * cstep * 4, input, ch * plane, plane)
            if (lib.ncnn_extractor_input(ex, inName, inMat) != 0) throw IOException("ncnn input failed")
            val result = ArrayList<Pair<FloatArray, IntArray>>(names.size)
            for (name in names) {
                val ref = PointerByReference()
                val te = System.nanoTime()
                if (lib.ncnn_extractor_extract(ex, name, ref) != 0) throw IOException("ncnn inference failed")
                extractNanos.addAndGet(System.nanoTime() - te)
                val out = ref.value
                try {
                    val dims = lib.ncnn_mat_get_dims(out)
                    val ow = lib.ncnn_mat_get_w(out); val oh = lib.ncnn_mat_get_h(out); val oc = lib.ncnn_mat_get_c(out)
                    val od = lib.ncnn_mat_get_data(out); val ocstep = lib.ncnn_mat_get_cstep(out).toLong()
                    result += if (dims >= 3) {
                        val p = ow * oh
                        val arr = FloatArray(oc * p)
                        for (ch in 0 until oc) od.read(ch * ocstep * 4, arr, ch * p, p)
                        arr to intArrayOf(oc, oh, ow)
                    } else {
                        val arr = FloatArray(ow * oh)
                        od.read(0, arr, 0, arr.size)
                        arr to (if (dims == 2) intArrayOf(oh, ow) else intArrayOf(ow))
                    }
                } finally { lib.ncnn_mat_destroy(out) }
            }
            return result
        } finally {
            lib.ncnn_extractor_destroy(ex)
            lib.ncnn_mat_destroy(inMat)
            lib.ncnn_allocator_destroy(blobs)
            lib.ncnn_allocator_destroy(work)
        }
    }

    override fun close() = lib.ncnn_net_destroy(net)

    companion object {
        // Precision knobs (debug sweeps in Bench).
        @Volatile var fp16Arith = true
        @Volatile var fp16Storage = true

        private val powersaveFn by lazy { runCatching { com.sun.jna.NativeLibrary.getInstance("ncnn").getFunction("_ZN4ncnn17set_cpu_powersaveEi") }.getOrNull() }
        private val bigCountFn by lazy { runCatching { com.sun.jna.NativeLibrary.getInstance("ncnn").getFunction("_ZN4ncnn17get_big_cpu_countEv") }.getOrNull() }

        /** Pins the calling thread (and ncnn's threads it starts) to 0 = all, 1 = little, 2 = big cores. */
        fun powersave(mode: Int) { Ncnn.lib; runCatching { powersaveFn?.invokeInt(arrayOf(mode)) } }
        val bigCores: Int get() { Ncnn.lib; return runCatching { bigCountFn?.invokeInt(arrayOf()) ?: 0 }.getOrDefault(0) }
    }
}
