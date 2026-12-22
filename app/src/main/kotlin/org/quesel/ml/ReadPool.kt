package org.quesel.ml

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reads text lines on up to four worker threads. Workers take the next line from a shared queue,
 * widest first, so a few long lines cannot leave the others idle; measured 1–3% faster than fixed
 * interleaved shares in release builds, with identical text.
 */
object ReadPool {
    /** Reads [quads] with [r]'s networks on [workers] threads; lines come back in [quads] order. */
    fun read(r: PaddleRecognizer, img: ArgbImage, quads: List<Quad>, workers: Int, powersave: Int,
             cancelled: () -> Boolean = { false }): List<TextLine> =
        ReadTiming.timed { readTimed(r, img, quads, workers, powersave, cancelled) }

    private fun readTimed(r: PaddleRecognizer, img: ArgbImage, quads: List<Quad>, workers: Int, powersave: Int,
                          cancelled: () -> Boolean): List<TextLine> {
        val n = minOf(workers, WorkerPool.MAX, quads.size)
        if (n <= 1) { // one reader: cancellation is checked between lines, like the pooled path
            if (powersave != 0) NcnnNet.powersave(powersave)
            val lines = ArrayList<TextLine>(quads.size)
            for (q in quads) { if (cancelled()) return emptyList(); lines.add(r.recognize(img, q) ?: continue) }
            return lines
        }
        // Reader time grows with the crop width, so the widest lines go first.
        val order = PaddleRecognizer.readOrder(quads)
        val next = AtomicInteger(); val stop = AtomicBoolean()
        val found = arrayOfNulls<TextLine>(quads.size)
        val futures = (0 until n).map { WorkerPool.pool.submit {
            val tb = ReadTiming.start()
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
            ReadTiming.busy(tb)
        } }
        WorkerPool.finish(futures, stop)
        return found.filterNotNull()
    }
}
