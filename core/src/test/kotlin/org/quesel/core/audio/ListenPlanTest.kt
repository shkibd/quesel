package org.quesel.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.audio.ListenPlan.Step

class ListenPlanTest {
    /** Polls every 250 ms from [from] to [to] and returns the steps that were not a wait, by time. */
    private fun ListenPlan.poll(from: Long, to: Long, loud: (Long) -> Boolean): Map<Long, Step> =
        (from..to step 250).associateWith { next(it, loud(it)) }.filterValues { it != Step.Wait }

    @Test
    fun theFirstLookupComesFiveSecondsAfterTheFirstSound() {
        val plan = ListenPlan(startedAt = 1_000, patienceMs = 60_000)
        val steps = plan.poll(1_000, 40_000) { it >= 20_000 }
        assertEquals(mapOf<Long, Step>(25_000L to Step.Lookup(5.0, false), 31_000L to Step.Lookup(11.0, true)), steps)
    }

    @Test
    fun aQuietPartAfterTheStartDoesNotStopTheClock() {
        val plan = ListenPlan(0, 60_000)
        val steps = plan.poll(0, 12_000) { it in 0..1_000 }
        assertEquals(listOf(5_000L, 11_000L), steps.keys.toList())
    }

    @Test
    fun nothingHeardEndsAfterThePatience() {
        val plan = ListenPlan(500, 11_000)
        assertEquals(Step.Wait, plan.next(11_250, false))
        assertFalse(plan.heard)
        assertEquals(Step.Silent, plan.next(11_500, false))
    }

    @Test
    fun soundAtTheLastMomentStillCounts() {
        val plan = ListenPlan(0, 11_000)
        assertEquals(Step.Wait, plan.next(11_000, true))
        assertTrue(plan.heard)
        assertEquals(Step.Lookup(5.0, false), plan.next(16_000, false))
    }

    @Test
    fun stoppingLooksUpEverythingSinceTheFirstSound() {
        val plan = ListenPlan(0, 60_000)
        assertNull(plan.stop(2_000))
        plan.next(3_000, true)
        assertEquals(4.0, plan.stop(7_000) ?: 0.0, 0.0)
        assertEquals(12.0, plan.stop(40_000) ?: 0.0, 0.0)
    }

    /** A slow lookup delays the next poll: it still gets no more than the longest useful recording. */
    @Test
    fun aLateLookupIsCapped() {
        val plan = ListenPlan(0, 11_000)
        plan.next(0, true)
        plan.next(5_000, true)
        assertEquals(Step.Lookup(12.0, true), plan.next(30_000, true))
        assertEquals(Step.Wait, plan.next(31_000, true))
    }
}
