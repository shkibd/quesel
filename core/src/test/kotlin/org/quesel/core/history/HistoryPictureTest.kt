package org.quesel.core.history

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPictureTest {
    @Test
    fun theWholeScreenKeepsNoPicture() {
        assertFalse(HistoryPicture.keeps(0, 0, 1080, 2340, 1080, 2340))
        // A drag around everything stops a few pixels short of the edges.
        assertFalse(HistoryPicture.keeps(10, 20, 1075, 2330, 1080, 2340))
        // Larger than the frame is still the whole frame.
        assertFalse(HistoryPicture.keeps(-5, -5, 2000, 3000, 1080, 2340))
    }

    @Test
    fun aSelectionKeepsItsPicture() {
        assertTrue(HistoryPicture.keeps(100, 200, 600, 900, 1080, 2340))
        // Full width but not full height is a selection (a paragraph, a banner).
        assertTrue(HistoryPicture.keeps(0, 500, 1080, 900, 1080, 2340))
        assertTrue(HistoryPicture.keeps(0, 0, 1080, 2000, 1080, 2340))
    }

    @Test
    fun emptyOrBrokenRectanglesKeepNothing() {
        assertFalse(HistoryPicture.keeps(100, 100, 100, 300, 1080, 2340))
        assertFalse(HistoryPicture.keeps(0, 0, 10, 10, 0, 0))
    }
}
