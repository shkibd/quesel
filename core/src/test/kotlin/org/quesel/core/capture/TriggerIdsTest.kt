package org.quesel.core.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerIdsTest {
    @Test
    fun parsesTheIdListAndIgnoresEmptyEntries() {
        assertEquals(listOf("1", "2", "3"), TriggerIds.parse("1,2,3"))
        assertEquals(listOf("2"), TriggerIds.parse(",2,"))
        assertTrue(TriggerIds.parse(null).isEmpty())
        assertTrue(TriggerIds.parse("").isEmpty())
    }

    @Test
    fun nextIdIsAboveTheHighestNumber() {
        assertEquals("4", TriggerIds.next(listOf("1", "3")))
        assertEquals("1", TriggerIds.next(emptyList()))
        assertEquals("8", TriggerIds.next(listOf("7", "not-a-number")))
    }

    @Test
    fun joinWritesTheSettingFormat() {
        assertEquals("1,2", TriggerIds.join(listOf("1", "2")))
        assertEquals("", TriggerIds.join(emptyList()))
    }

    @Test
    fun legacyMappingCoversTheOldSingleStrip() {
        val map = TriggerIds.legacy.toMap()
        assertEquals("length", map["edge_width"])
        assertEquals("thickness", map["edge_height"])
        assertEquals("open", map["edge_open"])
        assertEquals(9, TriggerIds.legacy.size)
    }
}
