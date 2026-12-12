package org.quesel.ml

import org.quesel.core.ocr.OcrTiming
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Read-pool debug traces: wall time of [ReadPool.read] calls, the workers' busy time inside
 * them, and the calls. [OcrTiming] turns the collection off for release builds, so they pay no
 * nanoTime and no atomics per read or line.
 */
internal object ReadTiming {
    val wallNanos = AtomicLong()
    val busyNanos = AtomicLong()
    val reads = AtomicInteger()

    /** Runs one read and records its wall time. */
    inline fun <T> timed(block: () -> T): T {
        if (!OcrTiming.enabled) return block()
        reads.incrementAndGet()
        val t0 = System.nanoTime()
        try { return block() } finally { wallNanos.addAndGet(System.nanoTime() - t0) }
    }

    /** A worker's busy-time start, or 0 when timing is off. */
    inline fun start(): Long = if (OcrTiming.enabled) System.nanoTime() else 0L

    /** Adds one worker's busy time; [t0] is 0 when timing is off. */
    inline fun busy(t0: Long) { if (t0 != 0L) busyNanos.addAndGet(System.nanoTime() - t0) }
}
