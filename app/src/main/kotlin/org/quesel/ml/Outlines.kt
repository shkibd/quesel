package org.quesel.ml

import android.os.Process
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.vision.NcnnOutlineNet
import org.quesel.core.vision.OutlineNet
import org.quesel.idlePool
import org.quesel.runSafely
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService

/**
 * The downloaded outline networks (YOLOE for the objects of a screen, EdgeTAM for taps it has no
 * answer to). They are run by [org.quesel.core.vision.ScreenOutlines]; this object only knows
 * whether they are there and supplies them.
 */
object Outlines {
    const val PACK = "outlines"
    /** ncnn's number for the big cores. */
    private const val FAST_CORES = 2

    val ready: Boolean get() = Models.installed(PACK)

    /** The packs to offer: none when installed, or when this build knows no place to get them. */
    fun missing(): List<String> = if (ready || Models.pack(PACK)?.downloadable != true) emptyList() else listOf(PACK)

    /** Its own threads: behind the text lines of the opening read, a tap would wait for that to end. */
    private val pool: ExecutorService by lazy { idlePool("outlines", WorkerPool.MAX, priority = Process.THREAD_PRIORITY_DISPLAY) }
    /** The threads of [onFastCores]: the pass over the screen, and a tap beside it. */
    private val runs: ExecutorService by lazy { idlePool("outlines-run", 2, priority = Process.THREAD_PRIORITY_DISPLAY) }
    private val pinned = ThreadLocal<Boolean>()

    /**
     * Whether this processor computes in fp16. Without it ncnn converts back and forth around
     * every layer, which takes longer than plain fp32.
     */
    private val fp16 by lazy { runSafely { File("/proc/cpuinfo").readText().contains("asimdhp") }.getOrDefault(false) }

    private enum class Part(val file: String) { FINDER("outline"), NAMES("names"), ENCODER("encoder"), DECODER("decoder") }

    private fun part(p: Part): NcnnNet = Runtime.ncnn(Models.file(PACK, "${p.file}.param"), Models.file(PACK, "${p.file}.bin"),
        Runtime.threads(), recognizer = false, fp16 = fp16)

    /**
     * Runs [block] on the phone's fast cores and waits for it. The opening read keeps every core
     * busy, and a network run lasts as long as its slowest thread: with one thread on a slow core
     * a tap took three times as long. The threads of [pool] and the networks' own ones are
     * started from here and so stay on the same cores; the caller's thread stays as it is.
     */
    fun <T> onFastCores(block: () -> T): T {
        if (pinned.get() == true) return block()
        return try { runs.submit(Callable { pin(); block() }).get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }

    /** For work nobody waits for: a pool whose threads are those of [onFastCores], so no other thread is held up meanwhile. */
    val fastCores = Executor { task -> runs.execute { pin(); task.run() } }

    private fun pin() { if (pinned.get() != true) { NcnnNet.powersave(FAST_CORES); pinned.set(true) } }

    /**
     * Loads the networks a screen needs, or does nothing when they are loaded; with [taps] also those
     * that only some taps need. Only inside [Runtime.use] and [onFastCores].
     */
    fun load(taps: Boolean = false) {
        val parts = if (taps) Part.entries else listOf(Part.FINDER, Part.NAMES)
        WorkerPool.all(parts.map { { part(it); Unit } }, WorkerPool.MAX, pool)
    }

    /** Loads the networks ahead of use, while the finger is still holding the edge. */
    fun warm() {
        if (Prefs.smartSelect) fastCores.execute { runSafely { if (ready) Runtime.use { load() } } }
    }

    /** Only inside [Runtime.use] and [onFastCores]. */
    fun net(): OutlineNet {
        val threads = Runtime.threads().coerceAtMost(WorkerPool.MAX)
        return NcnnOutlineNet(finder = part(Part.FINDER), names = part(Part.NAMES), encoder = { part(Part.ENCODER) }, decoder = { part(Part.DECODER) },
            workers = OutlineNet.Workers(threads) { jobs -> WorkerPool.all(jobs, threads, pool) })
    }
}
