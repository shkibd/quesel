package org.quesel.core.ui

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review 5 P1: coalescing the block publishes per display frame must not change the overlay set
 * the run ends with. The reference is [OldOverlaySlots], the old per-callback array.
 */
class OverlaySlotsEquivalenceTest {
    @Test
    fun `random arrival orders keep the old final set`() {
        val random = Random(20261212)
        repeat(200) { round ->
            val count = 1 + random.nextInt(40)
            val old = OldOverlaySlots(count)
            val now = OverlaySlots<String>(count)
            repeat(count * 2) { event ->
                val index = random.nextInt(count)
                val block = "block $event"
                old.put(index, block); now.put(index, block)
                assertEquals("round $round event $event", old.snapshot(), now.snapshot())
            }
            assertEquals("round $round final", old.snapshot(), now.snapshot())
        }
    }

    @Test
    fun aFallbackEngineReplacesTheEarlierBlocks() {
        val now = OverlaySlots<String>(3)
        now.put(0, "first 0"); now.put(1, "first 1")
        now.put(0, "fallback 0"); now.put(1, "fallback 1"); now.put(2, "fallback 2")
        assertEquals(listOf("fallback 0", "fallback 1", "fallback 2"), now.snapshot())
        assertTrue(now.any())
    }

    @Test
    fun emptyRunHasNothingToShow() {
        assertFalse(OverlaySlots<String>(4).any())
        assertEquals(emptyList<String>(), OverlaySlots<String>(4).snapshot())
    }
}
