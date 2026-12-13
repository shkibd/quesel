package org.quesel.core.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryLogTest {
    private fun entry(id: Long, time: Long, kind: HistoryKind = HistoryKind.TEXT, text: String = "query") =
        HistoryEntry(id = id, time = time, kind = kind, provider = "google", text = text,
            sourceApp = "com.example.app", url = "https://example.org/?q=x", from = "de", to = "en",
            thumbnail = "$id.jpg")

    @Test
    fun roundTripKeepsEveryFieldAndEscapesText() {
        val tricky = "say \"hello\" \\ path\nnext\tline \u0001 café 🎉"
        val e = entry(42, 1_700_000_000_000, HistoryKind.IMAGE_TEXT, tricky)
        val text = HistoryLog.encode(e)
        assertTrue("one line", '\n' !in text && '\r' !in text)
        assertEquals(e, HistoryLog.decode(text))
    }

    @Test
    fun decodeSkipsMalformedLinesAndUnknownFields() {
        assertNull(HistoryLog.decode("not json"))
        assertNull(HistoryLog.decode("{\"t\":1,\"k\":\"text\"}")) // no id
        assertNull(HistoryLog.decode("{\"id\":1,\"k\":\"text\"}")) // no time
        assertNull(HistoryLog.decode("{\"id\":1,\"t\":2}")) // no kind
        assertNull(HistoryLog.decode("""{"id":"1","t":2,"k":"text"}""")) // wrong type
        assertNull(HistoryLog.decode("""{"id":1,"t":2,"k":"not_a_kind"}""")) // unknown kind
        val e = HistoryLog.decode("""{"id":7,"t":8,"k":"text","x":"ignored"}""")
        assertEquals(HistoryEntry(7, 8, HistoryKind.TEXT), e)
    }

    @Test
    fun pruneDropsOldEntriesAndKeepsOnlyTheNewestCap() {
        val now = 1_700_000_000_000L
        val day = 86_400_000L
        val entries = listOf(
            entry(1, now - 40 * day), // too old
            entry(2, now - 2 * day),
            entry(3, now - 1 * day),
            entry(4, now),
        )
        val byAge = HistoryLog.prune(entries, now, keepDays = 30, cap = 10)
        assertEquals(listOf(2L, 3L, 4L), byAge.kept.map { it.id })
        assertEquals(listOf(1L), byAge.removed.map { it.id })

        val byCap = HistoryLog.prune(entries, now, keepDays = 0, cap = 2)
        assertEquals(listOf(3L, 4L), byCap.kept.map { it.id })
        assertEquals(listOf(1L, 2L), byCap.removed.map { it.id })
    }

    @Test
    fun keepDaysZeroKeepsEverythingByAge() {
        val now = 1_700_000_000_000L
        val old = entry(1, now - 10_000 * 86_400_000L)
        val result = HistoryLog.prune(listOf(old), now, keepDays = 0)
        assertEquals(listOf(old), result.kept)
        assertTrue(result.removed.isEmpty())
    }

    @Test
    fun entriesExactlyAtTheCutoffAreKept() {
        val now = 1_700_000_000_000L
        val e = entry(1, now - 7 * 86_400_000L)
        assertEquals(listOf(e), HistoryLog.prune(listOf(e), now, keepDays = 7).kept)
    }

    @Test
    fun filterMatchesEveryWordCaseInsensitively() {
        val a = entry(1, 1, HistoryKind.TRANSLATE, "Guten Morgen").copy(provider = "deepl")
        val b = entry(2, 2, HistoryKind.IMAGE, "")
        val all = listOf(a, b)
        assertEquals(listOf(a), HistoryLog.filter(all, "MORGEN deepl"))
        assertEquals(listOf(a), HistoryLog.filter(all, "translate"))
        assertEquals(all, HistoryLog.filter(all, "  "))
        assertTrue(HistoryLog.filter(all, "nothing").isEmpty())
    }

    @Test
    fun filterWithPrecomputedHaystacksMatchesThePlainFilter() {
        val all = listOf(entry(1, 1, HistoryKind.TRANSLATE, "Guten Morgen").copy(provider = "deepl"),
            entry(2, 2, HistoryKind.IMAGE, ""))
        val hay = all.map { HistoryLog.haystack(it) }
        assertEquals(HistoryLog.filter(all, "MORGEN deepl"), HistoryLog.filter(all, hay, "MORGEN deepl"))
        assertEquals(HistoryLog.filter(all, "  "), HistoryLog.filter(all, hay, "  "))
        assertTrue(HistoryLog.filter(all, hay, "nothing").isEmpty())
    }

    @Test
    fun aShortenedEntryRoundTrips() {
        val e = HistoryEntry(7, 8, HistoryKind.TEXT, text = "q", shortened = true)
        assertEquals(e, HistoryLog.decode(HistoryLog.encode(e)))
        assertEquals(false, HistoryLog.decode(HistoryLog.encode(e.copy(shortened = false)))?.shortened)
    }
}
