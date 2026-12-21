package org.quesel.core.ocr

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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

/**
 * One network (`.param` text or file + `.bin` weights) running on the CPU with its thread count.
 *
 * Safe to call [run]/[runAll]/[classify] from several threads: each run has its own extractor,
 * and the only shared lock is the short one that points the network at the run's allocators.
 * [close] may be called while runs are in flight: it stops new runs and destroys the native net
 * when the last one returns, so a close can never pull the net out from under an extractor.
 * Closing twice is a no-op.
 */
class NcnnNet private constructor(created: Long, private val fp16: Boolean? = null) : OcrNet, Closeable {
    private val handle: Long
    /** Every output the network exposes, in ncnn's order (object detectors have one per head). */
    val outputs: List<String>
    private val running = AtomicInteger()
    private val closed = AtomicBoolean()
    private val destroyed = AtomicBoolean()

    init {
        outputs = try {
            val names = NcnnJni.netOutputNames(created)
            if (names.isEmpty()) throw IOException("the network has no output")
            names.toList()
        } catch (t: Throwable) {
            // Anything after a successful native create must release the net, or the handle leaks.
            NcnnJni.netDestroy(created)
            throw t
        }
        handle = created
    }

    /** A network from a `.param` file and its `.bin` weights file. */
    constructor(param: File, bin: File, threads: Int) : this(create(param.path, bin.path, threads))

    /**
     * A network with its own precision instead of the global knobs: [fp16] true runs fp16
     * storage and arithmetic, false plain fp32 (the outline encoder loses edge accuracy in fp16).
     */
    constructor(param: File, bin: File, threads: Int, fp16: Boolean) :
        this(createWith(param.path, bin.path, threads, fp16), fp16)

    private val arith get() = fp16 ?: fp16Arith
    private val storage get() = fp16 ?: fp16Storage

    /**
     * A network whose param text is already in memory (a bundled rewrite read from the APK),
     * with the weights still in [bin]; no `.param` file is read or written.
     */
    constructor(param: ByteArray, bin: File, threads: Int) : this(
        createFromMemory(param, bin.path, threads),
    )

    /** Runs the network and reads its first output (the OCR models have exactly one). */
    override fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray> =
        timed { guarded { execute(input, shape, intArrayOf(0)) } }.first()

    /** Runs the network and reads every output (detectors have a class and a box tensor per feature level). */
    fun runAll(input: FloatArray, shape: IntArray): List<Pair<FloatArray, IntArray>> =
        timed { guarded { execute(input, shape, IntArray(outputs.size) { it }) } }

    /**
     * Forward pass plus the CTC greedy argmax of the first output, decoded in native code: the
     * steps x classes tensor stays in the ncnn Mat. Same per-step ids and scores as running the
     * network and scanning the FloatArray, without the copy.
     */
    override fun classify(input: FloatArray, shape: IntArray, out: CtcScratch): Int = timed { guarded {
        val c = shape[1]
        val h = shape[2]
        val w = shape[3]
        val t0 = System.nanoTime()
        var steps = NcnnJni.classify(handle, input, c, h, w, arith, storage, out.ids, out.scores)
        if (steps < 0) {
            out.ensure(-steps)
            steps = NcnnJni.classify(handle, input, c, h, w, arith, storage, out.ids, out.scores)
        }
        extractNanos.addAndGet(System.nanoTime() - t0)
        if (steps < 0) throw IOException("ncnn returned no recognition output")
        steps
    } }

    /** One input of [runInputs]: an ncnn blob name, its data and its ncnn shape (c, h, w; fewer for 1D/2D). */
    class Input(val name: String, val data: FloatArray, vararg val shape: Int)

    /** Runs a network with several named inputs and reads the outputs at [indices]. */
    fun runInputs(inputs: List<Input>, indices: IntArray): List<Pair<FloatArray, IntArray>> = timed { guarded {
        val shapes = IntArray(inputs.size * 4)
        inputs.forEachIndexed { i, input ->
            val s = input.shape
            require(s.size in 1..3) { "ncnn input ${input.name}: 1 to 3 dims" }
            shapes[i * 4] = s.size
            shapes[i * 4 + 1] = if (s.size == 3) s[0] else 1
            shapes[i * 4 + 2] = if (s.size >= 2) s[s.size - 2] else 1
            shapes[i * 4 + 3] = s[s.size - 1]
        }
        val data = arrayOfNulls<FloatArray>(indices.size)
        val outShapes = IntArray(indices.size * 5)
        val t0 = System.nanoTime()
        try {
            val n = NcnnJni.runInputs(handle, Array(inputs.size) { inputs[it].name }, Array(inputs.size) { inputs[it].data },
                shapes, arith, storage, indices, data, outShapes)
            if (n != indices.size) throw IOException("ncnn returned $n of ${indices.size} outputs")
        } finally {
            extractNanos.addAndGet(System.nanoTime() - t0)
        }
        indices.indices.map { i ->
            val found = data[i] ?: throw IOException("ncnn returned an empty output")
            found to intArrayOf(outShapes[i * 5 + 3], outShapes[i * 5 + 2], outShapes[i * 5 + 1])
        }
    } }

    /**
     * Registers a run so [close] waits for it. The increment-then-check order makes the race
     * safe: either [close] sees this run and defers the destroy, or this run sees the closed flag
     * and leaves before touching the net.
     */
    private fun enter() {
        running.incrementAndGet()
        if (closed.get()) {
            leave()
            throw IllegalStateException("the network is closed")
        }
    }

    private fun leave() {
        if (running.decrementAndGet() == 0 && closed.get()) destroy()
    }

    private fun destroy() {
        if (destroyed.compareAndSet(false, true)) NcnnJni.netDestroy(handle)
    }

    private inline fun <T> guarded(f: () -> T): T {
        enter()
        try {
            return f()
        } finally {
            leave()
        }
    }

    private inline fun <T> timed(f: () -> T): T {
        val t0 = System.nanoTime()
        try { return f() } finally { nanos.addAndGet(System.nanoTime() - t0); calls.incrementAndGet() }
    }

    /** Time spent in the whole call, Kotlin and native (debug traces). */
    val nanos = AtomicLong()
    val calls = AtomicInteger()
    /** Time inside the native call: option/allocator setup, forward pass and output copy. */
    val extractNanos = AtomicLong()
    fun stats(): String { val s = "${calls.get()} calls, ${nanos.get() / 1_000_000} ms in run, ${extractNanos.get() / 1_000_000} ms in ncnn"
        calls.set(0); nanos.set(0); extractNanos.set(0); return s }

    private fun execute(input: FloatArray, shape: IntArray, indices: IntArray): List<Pair<FloatArray, IntArray>> {
        val c = shape[1]
        val h = shape[2]
        val w = shape[3]
        val data = arrayOfNulls<FloatArray>(indices.size)
        val shapes = IntArray(indices.size * 5)
        val t0 = System.nanoTime()
        try {
            val n = NcnnJni.run(handle, input, c, h, w, arith, storage, indices, data, shapes)
            if (n != indices.size) throw IOException("ncnn returned $n of ${indices.size} outputs")
        } finally {
            extractNanos.addAndGet(System.nanoTime() - t0)
        }
        return indices.indices.map { i ->
            val found = data[i] ?: throw IOException("ncnn returned an empty output")
            val dims = shapes[i * 5]
            val ow = shapes[i * 5 + 1]
            val oh = shapes[i * 5 + 2]
            val oc = shapes[i * 5 + 3]
            found to when {
                dims >= 3 -> intArrayOf(oc, oh, ow)
                dims == 2 -> intArrayOf(oh, ow)
                else -> intArrayOf(ow)
            }
        }
    }

    /**
     * Stops new runs and releases the native network once the runs already in flight return.
     * Idempotent; a run started after this throws [IllegalStateException].
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (running.get() == 0) destroy()
    }

    companion object {
        // Precision knobs (debug sweeps in Bench).
        @Volatile var fp16Arith = true
        @Volatile var fp16Storage = true

        private fun create(param: String, bin: String, threads: Int): Long {
            NcnnJni.ensureLoaded()
            val created = NcnnJni.netCreate(param, bin, threads, fp16Arith, fp16Storage)
            if (created == 0L) throw IOException("Could not load ${File(param).name}")
            return created
        }

        private fun createWith(param: String, bin: String, threads: Int, fp16: Boolean): Long {
            NcnnJni.ensureLoaded()
            val created = NcnnJni.netCreate(param, bin, threads, fp16, fp16)
            if (created == 0L) throw IOException("Could not load ${File(param).name}")
            return created
        }

        private fun createFromMemory(param: ByteArray, bin: String, threads: Int): Long {
            NcnnJni.ensureLoaded()
            val created = NcnnJni.netCreateFromMemory(param, bin, threads, fp16Arith, fp16Storage)
            if (created == 0L) throw IOException("Could not load the bundled .param")
            return created
        }

        /** Pins the calling thread (and ncnn's threads it starts) to 0 = all, 1 = little, 2 = big cores. */
        fun powersave(mode: Int) {
            NcnnJni.ensureLoaded()
            NcnnJni.powersave(mode)
        }

        val bigCores: Int
            get() {
                NcnnJni.ensureLoaded()
                return NcnnJni.bigCores()
            }
    }
}
