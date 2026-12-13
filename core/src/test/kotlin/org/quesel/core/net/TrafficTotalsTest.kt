package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class TrafficTotalsTest {
    /** A run of readings through [TrafficTotals], as Net stores them: total, base, boot. */
    private class Store {
        var total = 0L; var base: Long? = null; var boot = -1
        fun read(now: Long, bootNow: Int) {
            total += TrafficTotals.grown(now, base, boot == bootNow)
            base = now; boot = bootNow
        }
        fun reset(now: Long, bootNow: Int) { total = 0; base = null; read(now, bootNow) }
    }

    @Test
    fun theStartReadingSetsTheBaseAndLaterTrafficCounts() {
        val s = Store()
        s.read(1_000, 1) // App start, before any request: the counter holds older traffic of this boot
        s.read(4_000, 1)
        assertEquals(3_000, s.total)
    }

    @Test
    fun aRestartInTheSameBootKeepsCounting() {
        val s = Store()
        s.read(0, 1); s.read(500, 1)
        s.read(900, 1) // a new process, same boot: the stored base still applies
        assertEquals(900, s.total)
    }

    @Test
    fun aRebootCountsTheNewCounterFromZero() {
        val s = Store()
        s.read(0, 1); s.read(800, 1)
        s.read(300, 2)
        assertEquals(1_100, s.total)
    }

    @Test
    fun aCounterThatWentBackwardsAddsNothing() {
        val s = Store()
        s.read(800, 1); s.read(200, 1)
        assertEquals(0, s.total)
    }

    @Test
    fun aResetCountsOnlyWhatFollows() {
        val s = Store()
        s.read(0, 1); s.read(5_000, 1)
        s.reset(5_000, 1)
        s.read(5_700, 1)
        assertEquals(700, s.total)
    }
}
