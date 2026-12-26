package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.net.DataTally.Traffic

class DataTallyTest {
    private val none = Traffic(0, 0)
    private val tally = DataTally(Traffic(1000, 5000)).also { it.look(Traffic(1000, 5000), none, page = false) }

    @Test
    fun aFewBytesWithoutARequestDoNotCount() {
        assertEquals(none, tally.look(Traffic(1052, 5052), none, page = false))
        assertEquals(none, tally.look(Traffic(1104, 5080), none, page = false))
    }

    @Test
    fun aRequestCountsWithWhatTheSystemSawForIt() {
        assertEquals(Traffic(700, 2300), tally.look(Traffic(1700, 7300), Traffic(500, 2000), page = false))
        assertEquals("closing its connection", Traffic(700, 2300), tally.look(Traffic(1752, 7352), Traffic(500, 2000), page = false))
        assertEquals(Traffic(1000, 3000), tally.look(Traffic(2000, 8000), Traffic(600, 2100), page = false))
    }

    @Test
    fun anOpenPageCountsUntilTheLookAfterItWasClosed() {
        assertEquals(Traffic(100, 9000), tally.look(Traffic(1100, 14000), none, page = true))
        assertEquals(Traffic(150, 9500), tally.look(Traffic(1150, 14500), none, page = false))
        assertEquals(Traffic(150, 9500), tally.look(Traffic(1200, 14600), none, page = false))
    }

    @Test
    fun aSystemCountThatWentBackDoesNotTakeAnythingAway() {
        tally.look(Traffic(1700, 7300), Traffic(500, 2000), page = false)
        assertEquals(Traffic(700, 2300), tally.look(none, Traffic(600, 2000), page = false))
    }
}
