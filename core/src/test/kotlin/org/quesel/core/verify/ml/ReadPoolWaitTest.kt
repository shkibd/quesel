package org.quesel.core.verify.ml

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Review finding 8: `ReadPool.readTimed` cancels the sibling futures when one worker throws and
 * then calls `get()` on all of them so the caller's `Runtime.use` does not end while they still
 * read. `Future.get()` on a cancelled future throws immediately even if the task is still
 * running, so the loop now asks the siblings to stop and waits for every `get()` instead. The
 * loop is copied here with a worker that models a native `recognize` call (an interrupt is not
 * observed until it returns).
 */
class ReadPoolWaitTest {
    /** The failure loop of `ReadPool.readTimed`, copied from ml/ReadPool.kt. */
    private fun waitLikeReadPool(futures: List<Future<*>>, stop: AtomicBoolean): Throwable? {
        var failure: Throwable? = null
        for (f in futures) {
            try { f.get() } catch (e: ExecutionException) {
                if (failure == null) { failure = e.cause ?: e; stop.set(true) }
            } catch (e: java.util.concurrent.CancellationException) {
                if (failure == null) failure = e
            } catch (e: InterruptedException) { stop.set(true); futures.forEach { it.cancel(true) }; throw e }
        }
        return failure
    }

    @Test
    fun oneThrowingWorkerStopsTheSiblingAndWaitsForIt() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val started = CountDownLatch(1)
            val finished = AtomicBoolean(false)
            val stop = AtomicBoolean()
            val failed = pool.submit { throw IllegalStateException("reader failed") }
            val native = pool.submit {
                started.countDown()
                // A native recognize call: the stop flag only shows up after it returns.
                try { Thread.sleep(300) } catch (e: InterruptedException) { Thread.sleep(300) }
                finished.set(true)
            }
            assertTrue("the second worker did not start", started.await(2, TimeUnit.SECONDS))
            val t0 = System.nanoTime()
            val failure = waitLikeReadPool(listOf(failed, native), stop)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(failure is IllegalStateException)
            assertTrue("the loop must wait for the sibling; it returned in $ms ms", ms >= 200)
            assertTrue("the worker must have finished before the loop returned", finished.get())
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    @Test
    fun aWorkerThatFinishesNormallyIsWaitedFor() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val finished = AtomicBoolean(false)
            val f = pool.submit { Thread.sleep(100); finished.set(true) }
            f.get()
            assertTrue(finished.get())
        } finally {
            pool.shutdownNow()
            pool.awaitTermination(2, TimeUnit.SECONDS)
        }
    }
}
