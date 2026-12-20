package org.quesel.core.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class HistoryOrderTest {
    @Test fun reusesOrderedSnapshotAndRepairsClockJumpsAndTies() {
        val entries = listOf(HistoryEntry(3, 10, HistoryKind.TEXT), HistoryEntry(2, 10, HistoryKind.TEXT),
            HistoryEntry(4, 9, HistoryKind.TEXT))
        val reversed = entries.reversed().asReversed()
        assertSame(reversed, reversed.newestFirst())
        assertEquals(entries, entries.reversed().newestFirst())
        assertEquals(entries, listOf(entries[1], entries[0], entries[2]).newestFirst())
    }
}
