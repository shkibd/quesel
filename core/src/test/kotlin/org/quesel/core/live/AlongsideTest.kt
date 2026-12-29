package org.quesel.core.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AlongsideTest {
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r).apply { isDaemon = true } }

    @Test fun jobsRunInOrderAndFinishWaitsForThem() {
        repeat(200) {
            val seen = ArrayList<Int>()
            val a = Alongside(pool)
            for (i in 0 until 20) a.add { seen += i }
            a.finish()
            assertEquals((0 until 20).toList(), seen)
        }
    }

    @Test(timeout = 10_000) fun aPoolWithoutAFreeThreadHoldsNothingUp() {
        val ran = ArrayList<Thread>()
        val a = Alongside(Executor { })
        repeat(3) { a.add { ran += Thread.currentThread() } }
        a.finish()
        assertEquals(List(3) { Thread.currentThread() }, ran)
    }

    @Test(timeout = 10_000) fun aJobRunsWhileTheCallerGoesOn() {
        val reached = CountDownLatch(1); val go = CountDownLatch(1)
        val a = Alongside(pool)
        a.add { reached.countDown(); go.await() }
        assertTrue("runs before finish is called", reached.await(5, TimeUnit.SECONDS))
        go.countDown()
        a.finish()
    }

    @Test(timeout = 10_000) fun theFirstFailureEndsTheRestAndReachesTheCaller() {
        val seen = ArrayList<Int>()
        val a = Alongside(Executor { })
        a.add { seen += 1 }
        a.add { throw IllegalStateException("two") }
        a.add { seen += 3 }
        assertEquals("two", assertThrows(IllegalStateException::class.java) { a.finish() }.message)
        assertEquals(listOf(1), seen)
    }
}
