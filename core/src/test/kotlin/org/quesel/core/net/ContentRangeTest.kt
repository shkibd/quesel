package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Content-Range parsing for the resumable model downloads. */
class ContentRangeTest {
    @Test
    fun aValidRangeParses() {
        val range = ContentRange.parse("bytes 100-199/2000")
        assertEquals(100L, range?.start)
        assertEquals(199L, range?.end)
        assertEquals(2000L, range?.total)
        assertTrue(ContentRange.continues("bytes 100-199/2000", have = 100, size = 2000))
    }

    @Test
    fun anAsteriskTotalIsUnknownButAccepted() {
        assertNull("unknown total", ContentRange.parse("bytes 100-199/*")?.total)
        assertTrue("an unknown total cannot contradict the pin",
            ContentRange.continues("bytes 100-199/*", have = 100, size = 2000))
    }

    @Test
    fun aMissingHeaderIsNoContinuation() {
        assertNull(ContentRange.parse(null))
        assertNull(ContentRange.parse(""))
        assertFalse(ContentRange.continues(null, have = 100, size = 2000))
    }

    @Test
    fun aDifferentStartOrTotalIsNoContinuation() {
        assertFalse(ContentRange.continues("bytes 50-199/2000", have = 100, size = 2000))
        assertFalse(ContentRange.continues("bytes 101-199/2000", have = 100, size = 2000))
        assertFalse(ContentRange.continues("bytes 100-199/2000", have = 100, size = 3000))
    }

    @Test
    fun malformedRangesAreRejected() {
        listOf(
            "bytes 100-199", "bytes 100-199/", "items 100-199/2000", "bytes 199-100/2000",
            "bytes -1-199/2000", "bytes 100--1/2000", "bytes 100-199/20x0", "bytes */2000",
            "bytes 100-199/2000junk", "bytes100-199/2000", "bytes 100 199/2000",
            "bytes 100-2000/2000", "bytes 9223372036854775808-1/1", "bytes 100-199/2000 extra",
        ).forEach { assertNull(it, ContentRange.parse(it)) }
    }
}
