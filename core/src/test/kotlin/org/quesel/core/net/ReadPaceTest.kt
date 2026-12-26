package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadPaceTest {
    @Test fun thePageIsReadMostOftenBeforeAnythingIsShown() {
        val waits = ReadPace.Phase.entries.map { ReadPace.next(it, cost = 10) }
        assertEquals(waits.sorted(), waits)
        assertTrue("the first results show within a tenth of a second", waits.first() <= 100)
    }

    @Test fun aSlowReadLeavesThePageAtLeastAsMuchTimeForItself() {
        for (phase in ReadPace.Phase.entries) for (cost in listOf(200L, 700L)) assertTrue(ReadPace.next(phase, cost) >= cost)
    }

    @Test fun aReadHeldUpByABusyPageDoesNotStopTheReading() {
        for (phase in ReadPace.Phase.entries) assertTrue(ReadPace.next(phase, cost = 20_000) <= 2_000)
        assertEquals(ReadPace.next(ReadPace.Phase.FIRST, 0), ReadPace.next(ReadPace.Phase.FIRST, -5))
    }

    @Test fun aShortListIsShownSoonAfterThePageHasLoaded() {
        assertTrue(ReadPace.complete(results = 4, pending = 0, sinceStart = 500, sinceLoaded = null))
        assertFalse("more may follow", ReadPace.complete(3, 0, sinceStart = 900, sinceLoaded = null))
        assertFalse(ReadPace.complete(3, 0, sinceStart = 900, sinceLoaded = 100))
        assertTrue(ReadPace.complete(3, 0, sinceStart = 1_400, sinceLoaded = 500))
        assertFalse("nothing is no list", ReadPace.complete(0, 0, sinceStart = 9_000, sinceLoaded = 8_000))
    }

    @Test fun aListWaitsForItsPicturesButNotForever() {
        assertFalse(ReadPace.complete(10, pending = 2, sinceStart = 1_000, sinceLoaded = 500))
        assertTrue(ReadPace.complete(10, pending = 2, sinceStart = 7_000, sinceLoaded = 500))
    }

    @Test fun aPageThatAsksSomethingFirstIsNotReadAllTheTime() {
        assertEquals(ReadPace.Phase.FIRST, ReadPace.phase(shown = false, loaded = false, writing = false, elsewhere = false))
        assertEquals(ReadPace.Phase.GROWING, ReadPace.phase(shown = false, loaded = true, writing = false, elsewhere = true))
        assertEquals(ReadPace.Phase.GROWING, ReadPace.phase(shown = true, loaded = false, writing = false, elsewhere = false))
        assertEquals(ReadPace.Phase.LATE, ReadPace.phase(shown = true, loaded = true, writing = false, elsewhere = false))
        assertEquals(ReadPace.Phase.GROWING, ReadPace.phase(shown = true, loaded = true, writing = true, elsewhere = false))
    }
}
