package org.quesel.core.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchProgressTest {
    @Test
    fun theTotalStaysWhenOneOfTheDownloadsEnds() {
        val b = BatchProgress()
        b.start("text", 100); b.start("objects", 10)
        b.progress("text", 40, 100); b.progress("objects", 10, 10)
        b.finished("objects")
        assertEquals(110, b.total); assertEquals(50, b.done)
        assertEquals(setOf("text"), b.running)
        assertFalse("objects" in b)
        b.progress("text", 90, 120)
        assertEquals("the download knows its size best", 130, b.total)
    }

    @Test
    fun aFailedDownloadLeavesAndTheNextBatchStartsAnew() {
        val b = BatchProgress()
        b.start("text", 100); b.start("objects", 10)
        b.dropped("text")
        assertEquals(10, b.total)
        b.finished("objects")
        assertEquals("nothing runs, the last one still counts", 10, b.done)
        b.start("text", 60)
        assertEquals(60, b.total); assertEquals(0, b.done); assertTrue("text" in b)
        b.progress("other", 5, 5)
        assertEquals(60, b.total)
    }
}
