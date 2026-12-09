package org.quesel.ml

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.ocr.PaddleOcr
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Reads text lines on up to four worker threads, each with its own single-threaded reader call
 * per line. Workers take the next line from a shared queue, widest first (reader time grows with
 * width), so a few long lines cannot leave the other workers idle. Against fixed interleaved
 * shares it measured 1–3% faster in release-compiled builds on the Dimensity and the Snapdragon
 * 845, with identical text.
 */
object ReadPool {
    /** Debug traces: wall time of [read] calls, the workers' busy time inside them, and the calls. */
    val wallNanos = AtomicLong(); val busyNanos = AtomicLong(); val reads = AtomicInteger()

    private val pool by lazy {
        Executors.newFixedThreadPool(4) { r -> Thread(r, "ocr-rec").apply { isDaemon = true } }
    }

    /** Reads [quads] with [r]'s networks on [workers] threads; lines come back in [quads] order. */
    fun read(r: PaddleOcr, img: ArgbImage, quads: List<Quad>, workers: Int, powersave: Int,
             cancelled: () -> Boolean = { false }): List<TextLine> {
        val t0 = System.nanoTime(); reads.incrementAndGet()
        try { return readTimed(r, img, quads, workers, powersave, cancelled) } finally { wallNanos.addAndGet(System.nanoTime() - t0) }
    }

    private fun readTimed(r: PaddleOcr, img: ArgbImage, quads: List<Quad>, workers: Int, powersave: Int,
                          cancelled: () -> Boolean): List<TextLine> {
        val n = minOf(workers, 4, quads.size)
        if (n <= 1) {
            if (powersave != 0) NcnnNet.powersave(powersave)
            return if (cancelled()) emptyList() else r.recognize(img, quads)
        }
        // Reader time grows with the crop width, so the widest lines go first.
        val order = quads.indices.sortedByDescending { PaddleOcr.recWidth(quads[it]) }
        val next = AtomicInteger()
        val found = arrayOfNulls<TextLine>(quads.size)
        (0 until n).map { pool.submit {
            val tb = System.nanoTime()
            // Only a real mode needs the affinity change: ncnn's set_cpu_powersave also starts
            // an OpenMP team sized to the enabled cores, so calling it with 0 in each of the
            // four workers left four idle teams (tens of threads) behind after every read.
            if (powersave != 0) NcnnNet.powersave(powersave)
            val reader = r.copy() // one pipeline object per worker: it keeps its own buffers
            while (true) {
                // A superseded run stops taking lines; the lines already read are discarded with it.
                if (cancelled()) break
                val i = next.getAndIncrement()
                if (i >= order.size) break
                val q = order[i]
                found[q] = reader.recognize(img, listOf(quads[q])).firstOrNull()
            }
            busyNanos.addAndGet(System.nanoTime() - tb)
        } }.forEach { it.get() }
        return found.filterNotNull()
    }
}
