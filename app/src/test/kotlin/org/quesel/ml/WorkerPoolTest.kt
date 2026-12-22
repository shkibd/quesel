package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class WorkerPoolTest {
    @Test
    fun runsEveryJobOnceAndWaitsForAll() {
        for (workers in listOf(1, 4, 9)) {
            val runs = List(30) { AtomicInteger() }
            WorkerPool.all(runs.map { r -> { Thread.sleep(1); r.incrementAndGet(); Unit } }, workers)
            assertEquals("$workers workers", List(30) { 1 }, runs.map { it.get() })
        }
    }

    @Test
    fun aFailureIsReportedOnlyWhenNoJobRunsAnyMore() {
        val running = AtomicInteger()
        val cause = IllegalStateException("network closed")
        val jobs = List(12) { i -> {
            running.incrementAndGet()
            try { if (i == 1) throw cause; Thread.sleep(20) } finally { running.decrementAndGet() }
        } }
        assertSame(cause, assertThrows(IllegalStateException::class.java) { WorkerPool.all(jobs, 4) })
        assertEquals("the caller may close the networks now", 0, running.get())
    }
}
