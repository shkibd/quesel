package org.quesel.ml

import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Many small network runs side by side: the lines of a screen ([ReadPool]) and the outline clues ([Outlines], on its own threads). */
internal object WorkerPool {
    const val MAX = 4
    val pool: ExecutorService by lazy { org.quesel.idlePool("ocr-rec", MAX) } // gone after 30 s without work

    /** Runs [jobs] on up to [workers] threads of [on], taken in order, and returns when all have ended. */
    fun all(jobs: List<() -> Unit>, workers: Int, on: ExecutorService = pool) {
        val n = minOf(workers, MAX, jobs.size)
        if (n <= 1) return jobs.forEach { it() }
        val next = AtomicInteger(); val stop = AtomicBoolean()
        finish((0 until n).map { on.submit {
            while (!stop.get()) jobs.getOrNull(next.getAndIncrement())?.invoke() ?: break
        } }, stop)
    }

    /**
     * If one worker throws, asks the others to stop but lets every get() finish: they share the
     * caller's networks, so returning early would let Runtime.use end while they still run.
     */
    fun finish(futures: List<Future<*>>, stop: AtomicBoolean) {
        var failure: Throwable? = null
        for (f in futures) {
            try { f.get() } catch (e: ExecutionException) {
                if (failure == null) { failure = e.cause ?: e; stop.set(true) }
            } catch (e: CancellationException) {
                if (failure == null) failure = e
            } catch (e: InterruptedException) {
                stop.set(true); drainReaders(futures) // a native read cannot be aborted; the networks close after this
                throw e
            }
        }
        failure?.let { throw it }
    }
}
