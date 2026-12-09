package org.quesel.core.verify.ocr

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.NcnnNet

/**
 * The close contract added for finding 3, exercised against the real desktop ncnn library: a
 * close during runs must not free the net under an extractor, must never hang, and runs after it
 * must fail cleanly with [IllegalStateException].
 */
class NcnnCloseTest {
    private val input = FloatArray(3 * 320 * 320) { 0.1f }
    private val shape = intArrayOf(1, 3, 320, 320)

    private fun newNet(): NcnnNet {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        return checkNotNull(net)
    }

    @Test
    fun runAfterCloseFailsCleanlyAndCloseIsIdempotent() {
        val net = newNet()
        net.runAll(input, shape)
        net.close()
        net.close()
        assertTrue("the net must be destroyed after close", destroyed(net))
        val error = assertThrows(IllegalStateException::class.java) { net.runAll(input, shape) }
        assertTrue(checkNotNull(error.message).contains("closed"))
        // The failed run must not have resurrected the net or freed it twice.
        assertTrue(destroyed(net))
    }

    @Test
    fun aRunThatThrowsDoesNotLeaveTheRunCounterStuck() {
        val net = newNet()
        // A malformed shape throws inside forward, after the run was registered.
        assertThrows(ArrayIndexOutOfBoundsException::class.java) {
            net.runAll(FloatArray(1), intArrayOf(1, 3, 320))
        }
        assertTrue("a throwing run must leave the counter", running(net) == 0)
        net.close()
        assertTrue("close must free the net after the throwing run", destroyed(net))
        assertThrows(IllegalStateException::class.java) { net.runAll(input, shape) }
    }

    @Test
    fun closeDuringRunsDoesNotCrashAndFreesOnlyWhenTheyReturn() {
        val net = newNet()
        val started = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val successes = AtomicInteger()
        val failures = Collections.synchronizedList(ArrayList<Throwable>())
        val workers = (0 until 3).map {
            Thread {
                started.countDown()
                var i = 0
                while (!done.get() && i < 500) {
                    try {
                        net.runAll(input, shape)
                        successes.incrementAndGet()
                    } catch (e: IllegalStateException) {
                        break // expected once close() has run
                    } catch (t: Throwable) {
                        failures += t
                        break
                    }
                    i++
                }
            }.apply { isDaemon = true; start() }
        }
        started.await()
        Thread.sleep(25)
        val t0 = System.nanoTime()
        net.close()
        val closeMillis = (System.nanoTime() - t0) / 1_000_000
        assertTrue("close must not block on an in-flight run, took ${closeMillis}ms", closeMillis < 1000)
        done.set(true)
        for (worker in workers) {
            worker.join(10_000)
            assertFalse("a run thread is stuck", worker.isAlive)
        }
        assertTrue("unexpected failure: $failures", failures.isEmpty())
        assertTrue("no run succeeded before close", successes.get() > 0)
        assertTrue("the net must be freed once the last run returned", destroyed(net))
        assertThrows(IllegalStateException::class.java) { net.runAll(input, shape) }
    }

    @Test
    fun closeDefersDestructionToTheLastRegisteredRun() {
        val net = newNet()
        val running = field(net, "running") as AtomicInteger
        // Stand in for a run that has entered but not returned; close must not free the net.
        running.incrementAndGet()
        net.close()
        assertFalse("close freed the net under a registered run", destroyed(net))
        val leave = NcnnNet::class.java.getDeclaredMethod("leave")
        leave.isAccessible = true
        leave.invoke(net)
        assertTrue("the last run must free the net", destroyed(net))
    }

    @Test
    fun concurrentDoubleCloseIsSafe() {
        val net = newNet()
        val go = CountDownLatch(1)
        val failures = Collections.synchronizedList(ArrayList<Throwable>())
        val closers = (0 until 2).map {
            Thread {
                go.await()
                try { net.close() } catch (t: Throwable) { failures += t }
            }.apply { isDaemon = true; start() }
        }
        go.countDown()
        for (closer in closers) closer.join(10_000)
        assertTrue("double close failed: $failures", failures.isEmpty())
        assertTrue(destroyed(net))
        assertThrows(IllegalStateException::class.java) { net.runAll(input, shape) }
    }

    private fun field(net: NcnnNet, name: String): Any {
        val f = NcnnNet::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(net)
    }

    private fun running(net: NcnnNet): Int = (field(net, "running") as AtomicInteger).get()

    private fun destroyed(net: NcnnNet): Boolean = (field(net, "destroyed") as AtomicBoolean).get()
}
