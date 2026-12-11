package org.quesel.ml

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Reads text lines on up to four worker threads. Workers take the next line from a shared queue,
 * widest first, so a few long lines cannot leave the others idle; measured 1–3% faster than fixed
 * interleaved shares in release builds, with identical text.
 */
object ReadPool {
    /** Debug traces: wall time of [read] calls, the workers' busy time inside them, and the calls. */
    val wallNanos = AtomicLong(); val busyNanos = AtomicLong(); val reads = AtomicInteger()

    private val pool by lazy { org.quesel.idlePool("ocr-rec", 4) } // gone after 30 s without a read

    /** Reads [quads] with [r]'s networks on [workers] threads; lines come back in [quads] order. */
    fun read(r: PaddleRecognizer, img: ArgbImage, quads: List<Quad>, workers: Int, powersave: Int,
             cancelled: () -> Boolean = { false }): List<TextLine> {
        val t0 = System.nanoTime(); reads.incrementAndGet()
        try { return readTimed(r, img, quads, workers, powersave, cancelled) } finally { wallNanos.addAndGet(System.nanoTime() - t0) }
    }

    private fun readTimed(r: PaddleRecognizer, img: ArgbImage, quads: List<Quad>, workers: Int, powersave: Int,
                          cancelled: () -> Boolean): List<TextLine> {
        val n = minOf(workers, 4, quads.size)
        if (n <= 1) { // one reader: cancellation is checked between lines, like the pooled path
            if (powersave != 0) NcnnNet.powersave(powersave)
            val lines = ArrayList<TextLine>(quads.size)
            for (q in quads) { if (cancelled()) return emptyList(); lines.add(r.recognize(img, q) ?: continue) }
            return lines
        }
        // Reader time grows with the crop width, so the widest lines go first.
        val order = quads.indices.sortedByDescending { PaddleRecognizer.recWidth(quads[it]) }
        val next = AtomicInteger(); val stop = java.util.concurrent.atomic.AtomicBoolean()
        val found = arrayOfNulls<TextLine>(quads.size)
        val futures = (0 until n).map { pool.submit {
            val tb = System.nanoTime()
            // Only a real mode needs the affinity change: ncnn's set_cpu_powersave also starts an
            // OpenMP team per call, so 0 in each worker left four idle teams behind after every read.
            if (powersave != 0) NcnnNet.powersave(powersave)
            val reader = r.copy() // one pipeline object per worker: it keeps its own buffers
            while (true) {
                // A superseded run stops taking lines; the lines already read are discarded with it.
                if (cancelled() || stop.get() || Thread.interrupted()) break
                val i = next.getAndIncrement()
                if (i >= order.size) break
                val q = order[i]
                found[q] = reader.recognize(img, quads[q])
            }
            busyNanos.addAndGet(System.nanoTime() - tb)
        } }
        // If one reader throws, ask the others to stop but let every get() finish: they share the
        // caller's networks, so returning early would let Runtime.use end while they still read.
        var failure: Throwable? = null
        for (f in futures) {
            try { f.get() } catch (e: java.util.concurrent.ExecutionException) {
                if (failure == null) { failure = e.cause ?: e; stop.set(true) }
            } catch (e: java.util.concurrent.CancellationException) {
                if (failure == null) failure = e
            } catch (e: InterruptedException) {
                stop.set(true); drainReaders(futures) // a native read cannot be aborted; the networks close after this
                throw e
            }
        }
        failure?.let { throw it }
        return found.filterNotNull()
    }
}
