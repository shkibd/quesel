package org.quesel.core.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerSettingsTest {
    @Test
    fun everyStoredValueRoundTrips() {
        for (e in TriggerEdge.entries) assertEquals(e, TriggerEdge.of(e.wire))
        for (g in TriggerGesture.entries) assertEquals(g, TriggerGesture.of(g.wire))
        for (o in TriggerOpen.entries) assertEquals(o, TriggerOpen.of(o.wire))
        assertEquals(listOf("bottom", "top", "left", "right"), TriggerEdge.entries.map { it.wire })
        assertEquals(listOf("hold", "double", "swipe"), TriggerGesture.entries.map { it.wire })
        assertEquals(listOf("hold", "release"), TriggerOpen.entries.map { it.wire })
    }

    @Test
    fun unknownAndEmptyValuesParseToNull() {
        assertNull(TriggerEdge.of(null))
        assertNull(TriggerEdge.of(""))
        assertNull(TriggerEdge.of("Left"))
        assertNull(TriggerGesture.of(null))
        assertNull(TriggerGesture.of(""))
        assertNull(TriggerGesture.of("longpress"))
        assertNull(TriggerOpen.of(null))
        assertNull(TriggerOpen.of(""))
        assertNull(TriggerOpen.of("Open"))
    }

    @Test
    fun onlyTheSideEdgesAreVertical() {
        assertTrue(TriggerEdge.LEFT.vertical)
        assertTrue(TriggerEdge.RIGHT.vertical)
        assertFalse(TriggerEdge.BOTTOM.vertical)
        assertFalse(TriggerEdge.TOP.vertical)
    }

    @Test
    fun inwardIsTheMoveAwayFromEachEdge() {
        // A finger moving 30 px right and 50 px up: up is inward only from the bottom edge.
        assertEquals(50f, TriggerEdge.BOTTOM.inward(30f, -50f), 0f)
        assertEquals(-50f, TriggerEdge.TOP.inward(30f, -50f), 0f)
        assertEquals(30f, TriggerEdge.LEFT.inward(30f, -50f), 0f)
        assertEquals(-30f, TriggerEdge.RIGHT.inward(30f, -50f), 0f)
    }
}
