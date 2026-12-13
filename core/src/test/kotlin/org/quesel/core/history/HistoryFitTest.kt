package org.quesel.core.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryFitTest {
    @Test
    fun aLongAddressIsKeptWholeOrNotAtAll() {
        val longUrl = "https://example.org/?q=" + "%E4%B8%AD".repeat(1000)
        // Rebuildable from its whole text: no address stored, but not shortened.
        assertEquals(HistoryFit.Fitted("query", "", false), HistoryFit.fit("query", longUrl, true, 2000, 8192))
        // An upload's result page cannot be built again: copy-only, marked shortened.
        assertEquals(HistoryFit.Fitted("query", "", true), HistoryFit.fit("query", longUrl, false, 2000, 8192))
        assertEquals(HistoryFit.Fitted("query", "https://a.example/", false), HistoryFit.fit("query", "https://a.example/", false, 2000, 8192))
    }

    @Test
    fun cutTextIsMarkedAndKeepsWholeCharacters() {
        val f = HistoryFit.fit("ab\uD83D\uDE00cd", "", true, 3, 8192)
        assertEquals("ab", f.text) // the emoji's pair is not split
        assertEquals(true, f.shortened)
        assertEquals(HistoryFit.Fitted("abc", "", false), HistoryFit.fit("abc", "", true, 3, 8192))
    }

    @Test
    fun onlySearchesAndTheTranslatePageAreRebuilt() {
        assertTrue(HistoryFit.rebuildable(HistoryKind.TEXT, "custom"))
        assertTrue(HistoryFit.rebuildable(HistoryKind.TRANSLATE, "gt"))
        assertEquals(false, HistoryFit.rebuildable(HistoryKind.TRANSLATE, "deepl"))
        assertEquals(false, HistoryFit.rebuildable(HistoryKind.IMAGE, "google"))
    }
}
