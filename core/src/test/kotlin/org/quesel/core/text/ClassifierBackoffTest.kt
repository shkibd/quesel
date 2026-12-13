package org.quesel.core.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassifierBackoffTest {
    private val start = 1_000_000L
    private val empty = ClassifierBackoff.State()

    @Test
    fun aFastCallChangesNothing() {
        val state = ClassifierBackoff.afterCall(empty, start, 250L)
        assertEquals(empty, state)
        assertTrue(ClassifierBackoff.allowed(state, start))
    }

    @Test
    fun oneTimeoutDoesNotPause() {
        val state = ClassifierBackoff.afterCall(empty, start, ClassifierBackoff.HUNG_MS + 50_000L)
        assertEquals(1, state.hungs.size)
        assertEquals(0L, state.pausedUntil)
        assertTrue(ClassifierBackoff.allowed(state, start + 100_000L))
    }

    @Test
    fun twoTimeoutsWithinTheWindowPauseTheClassifier() {
        val first = ClassifierBackoff.afterCall(empty, start, ClassifierBackoff.HUNG_MS)
        val second = ClassifierBackoff.afterCall(first, start + 60_000L, ClassifierBackoff.HUNG_MS)
        val pausedAt = start + 60_000L
        assertFalse(ClassifierBackoff.allowed(second, pausedAt))
        assertFalse(ClassifierBackoff.allowed(second, pausedAt + ClassifierBackoff.PAUSE_MS - 1))
        assertEquals(emptyList<Long>(), second.hungs)
        assertEquals(pausedAt + ClassifierBackoff.PAUSE_MS, second.pausedUntil)
    }

    @Test
    fun timeoutsOutsideTheWindowDoNotAddUp() {
        val first = ClassifierBackoff.afterCall(empty, start, ClassifierBackoff.HUNG_MS)
        val later = start + ClassifierBackoff.WINDOW_MS + 1
        val second = ClassifierBackoff.afterCall(first, later, ClassifierBackoff.HUNG_MS)
        assertEquals(1, second.hungs.size)
        assertTrue(ClassifierBackoff.allowed(second, later))
    }

    @Test
    fun thePauseEndsAndCallsAreAllowedAgain() {
        val first = ClassifierBackoff.afterCall(empty, start, ClassifierBackoff.HUNG_MS)
        val second = ClassifierBackoff.afterCall(first, start + 1_000L, ClassifierBackoff.HUNG_MS)
        val end = second.pausedUntil
        assertTrue(ClassifierBackoff.allowed(second, end))
        // The next hung call starts a new count instead of reusing the paused ones.
        val after = ClassifierBackoff.afterCall(second, end + 5_000L, ClassifierBackoff.HUNG_MS)
        assertEquals(1, after.hungs.size)
        assertEquals(0L, after.pausedUntil)
    }
}
