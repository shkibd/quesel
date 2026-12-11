package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent checks of the HTTP Content-Range parser and of the partial-download continuation
 * rule, written from RFC 9110's `bytes <start>-<end>/<total>` form only.
 */
class VerifyContentRangeTest {
    private data class Expect(val header: String, val start: Long, val end: Long, val total: Long?)

    private fun parsed(header: String): ContentRange {
        val range = ContentRange.parse(header)
        assertNotNull("expected to parse: '$header'", range)
        return checkNotNull(range)
    }

    private fun rejected(header: String?) {
        assertNull("expected to be rejected: '$header'", ContentRange.parse(header))
    }

    @Test
    fun parsesSatisfiedRangesWithExactValues() {
        val cases = listOf(
            Expect("bytes 0-99/100", 0, 99, 100),
            Expect("bytes 0-0/1", 0, 0, 1),
            Expect("bytes 5-5/10", 5, 5, 10),
            Expect("bytes 0-9/10", 0, 9, 10),
            Expect("bytes 1024-2047/4096", 1024, 2047, 4096),
            Expect("bytes 1024-2047/*", 1024, 2047, null),
            Expect("bytes 0-99/*", 0, 99, null),
        )
        for (case in cases) {
            val range = parsed(case.header)
            assertEquals("start of '${case.header}'", case.start, range.start)
            assertEquals("end of '${case.header}'", case.end, range.end)
            assertEquals("total of '${case.header}'", case.total, range.total)
        }
    }

    @Test
    fun acceptsTheUnitCaseInsensitively() {
        for (header in listOf("BYTES 0-99/100", "Bytes 0-99/100", "bYtEs 0-99/100")) {
            val range = parsed(header)
            assertEquals(0L, range.start)
            assertEquals(99L, range.end)
            assertEquals(100L, range.total)
        }
    }

    @Test
    fun ignoresSurroundingWhitespace() {
        for (header in listOf(" bytes 0-99/100", "bytes 0-99/100 ", "  bytes 0-99/100  ", "\tbytes 0-99/100\n")) {
            val range = parsed(header)
            assertEquals(0L, range.start)
            assertEquals(99L, range.end)
            assertEquals(100L, range.total)
        }
    }

    @Test
    fun rejectsNullAndBlankValues() {
        rejected(null)
        rejected("")
        rejected(" ")
        rejected("   \t\r\n ")
    }

    @Test
    fun rejectsAnotherUnit() {
        rejected("items 0-1/2")
        rejected("bytes2 0-1/2")
        rejected("byte 0-1/2")
        rejected("0-1/2")
        rejected("bytes: 0-1/2")
    }

    @Test
    fun rejectsTheUnsatisfiedForm() {
        rejected("bytes */1000")
        rejected("bytes */0")
        rejected("bytes */*")
        rejected("bytes */")
    }

    @Test
    fun rejectsMissingOrMalformedParts() {
        rejected("bytes 0-99")
        rejected("bytes /100")
        rejected("bytes 0-99/")
        rejected("bytes 0-99/100/200")
        rejected("bytes 0-99-100/200")
        rejected("bytes 0/100")
        rejected("bytes")
    }

    @Test
    fun rejectsNonDigitsAndSigns() {
        rejected("bytes -1-5/10")
        rejected("bytes 0-5/1e3")
        rejected("bytes 0-5/1.0")
        rejected("bytes +0-5/10")
        rejected("bytes 0-+5/10")
        rejected("bytes 0-5/+10")
        rejected("bytes 0-5/-10")
        rejected("bytes 0-5/ 10")
        rejected("bytes 0-5/1_0")
        rejected("bytes 0x0-5/10")
    }

    @Test
    fun rejectsTrailingJunkAfterTheTotal() {
        rejected("bytes 0-99/100x")
        rejected("bytes 0-99/100 junk")
        rejected("bytes 0-99/100;")
    }

    @Test
    fun rejectsEndBeforeStartButAcceptsASingleByteRange() {
        rejected("bytes 5-4/10")
        rejected("bytes 1-0/*")
        val single = parsed("bytes 4-4/10")
        assertEquals(4L, single.start)
        assertEquals(4L, single.end)
        assertEquals(10L, single.total)
    }

    @Test
    fun checksEndAgainstAKnownTotal() {
        rejected("bytes 0-10/10")
        rejected("bytes 0-0/0")
        rejected("bytes 0-100/10")
        rejected("bytes 10-10/10")
        rejected("bytes 9-10/10")
        val lastByte = parsed("bytes 9-9/10")
        assertEquals(9L, lastByte.end)
        assertEquals(10L, lastByte.total)
        // An unknown total cannot contradict end.
        val unknown = parsed("bytes 0-100/*")
        assertEquals(100L, unknown.end)
        assertNull(unknown.total)
    }

    @Test
    fun parsesValuesLargerThanIntRange() {
        val range = parsed("bytes 5000000000-5000000009/10000000000")
        assertEquals(5_000_000_000L, range.start)
        assertEquals(5_000_000_009L, range.end)
        assertEquals(10_000_000_000L, range.total)

        val openEnded = parsed("bytes 5000000000-5000000000/*")
        assertEquals(5_000_000_000L, openEnded.start)
        assertEquals(5_000_000_000L, openEnded.end)
        assertNull(openEnded.total)
    }

    @Test
    fun acceptsLeadingZeros() {
        val range = parsed("bytes 000-009/0010")
        assertEquals(0L, range.start)
        assertEquals(9L, range.end)
        assertEquals(10L, range.total)
    }

    @Test
    fun continuesOnlyWhenStartAndKnownTotalMatch() {
        assertTrue(ContentRange.continues("bytes 100-199/1000", 100, 1000))
        assertTrue(ContentRange.continues("bytes 0-0/1000", 0, 1000))
        assertTrue(ContentRange.continues("bytes 999-999/1000", 999, 1000))
        assertTrue(ContentRange.continues("BYTES 100-199/1000", 100, 1000))
        assertTrue(ContentRange.continues(" bytes 100-199/1000 ", 100, 1000))
        assertTrue(ContentRange.continues("bytes 5000000000-5000000099/10000000000", 5_000_000_000, 10_000_000_000))
    }

    @Test
    fun acceptsAnUnknownTotalRegardlessOfThePinnedSize() {
        assertTrue(ContentRange.continues("bytes 100-199/*", 100, 1000))
        assertTrue(ContentRange.continues("bytes 100-199/*", 100, 7))
        assertTrue(ContentRange.continues("bytes 0-0/*", 0, 0))
        assertTrue(ContentRange.continues("bytes 5000000000-5000000099/*", 5_000_000_000, 123))
    }

    @Test
    fun rejectsAStartThatDiffersFromHave() {
        assertFalse(ContentRange.continues("bytes 100-199/1000", 99, 1000))
        assertFalse(ContentRange.continues("bytes 100-199/1000", 101, 1000))
        assertFalse(ContentRange.continues("bytes 0-99/1000", 100, 1000))
        assertFalse(ContentRange.continues("bytes 0-99/1000", -1, 1000))
    }

    @Test
    fun rejectsAKnownTotalThatDiffersFromSize() {
        assertFalse(ContentRange.continues("bytes 100-199/1000", 100, 999))
        assertFalse(ContentRange.continues("bytes 100-199/1000", 100, 1001))
        assertFalse(ContentRange.continues("bytes 0-9/10", 0, 0))
        assertFalse(ContentRange.continues("bytes 5000000000-5000000099/10000000000", 5_000_000_000, 10_000_000_001))
    }

    @Test
    fun rejectsAnInvalidOrMissingHeader() {
        assertFalse(ContentRange.continues(null, 0, 100))
        assertFalse(ContentRange.continues("", 0, 100))
        assertFalse(ContentRange.continues(" ", 0, 100))
        assertFalse(ContentRange.continues("items 0-1/2", 0, 2))
        assertFalse(ContentRange.continues("bytes */1000", 1000, 1000))
        assertFalse(ContentRange.continues("bytes 5-4/10", 5, 10))
        assertFalse(ContentRange.continues("bytes 0-10/10", 0, 10))
        assertFalse(ContentRange.continues("bytes 0-99", 0, 100))
    }
}
