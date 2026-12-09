package org.quesel.core.verify.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryKind
import org.quesel.core.history.HistoryLog

/** Independent verification that every kind the base app wrote still loads with the same meaning. */
class HistoryKindCompatTest {
    /** The wire strings the base `HistoryKind` object wrote (`HistoryLog.kt` before the enum). */
    private val baseWireKinds = mapOf(
        "text" to HistoryKind.TEXT,
        "image" to HistoryKind.IMAGE,
        "image_text" to HistoryKind.IMAGE_TEXT,
        "ai" to HistoryKind.AI,
        "translate" to HistoryKind.TRANSLATE,
        "translate_screen" to HistoryKind.TRANSLATE_SCREEN,
        "code" to HistoryKind.CODE,
    )

    @Test
    fun everyBaseKindLineLoadsToTheSameEntry() {
        for ((wire, kind) in baseWireKinds) {
            val line = """{"v":1,"id":7,"t":1700000000000,"k":"$wire","p":"google","q":"query"}"""
            val e = HistoryLog.decode(line)
            assertEquals("kind $wire", kind, e?.kind)
            assertEquals("id $wire", 7L, e?.id)
            assertEquals("time $wire", 1_700_000_000_000L, e?.time)
            assertEquals("provider $wire", "google", e?.provider)
        }
    }

    @Test
    fun encodeWritesTheBaseWireStrings() {
        for ((wire, kind) in baseWireKinds) {
            val e = HistoryEntry(1, 2, kind, text = "q")
            assertTrue("wire $wire", "\"k\":\"$wire\"" in HistoryLog.encode(e))
            assertEquals(e, HistoryLog.decode(HistoryLog.encode(e)))
        }
    }

    @Test
    fun searchStillFindsTheKindWireString() {
        val screen = HistoryEntry(1, 2, HistoryKind.TRANSLATE_SCREEN, text = "Hallo")
        val text = HistoryEntry(3, 4, HistoryKind.TEXT, text = "Hallo")
        val hits = HistoryLog.filter(listOf(screen, text), listOf(HistoryLog.haystack(screen), HistoryLog.haystack(text)), "translate_screen")
        assertEquals(listOf(screen), hits)
    }

    @Test
    fun unknownKindIsDroppedInsteadOfLoadedWithTheOldFallback() {
        // The base HistoryLog kept any string; the enum now drops the whole line. This is a
        // deliberate compatibility choice, recorded here so the behaviour change is visible.
        assertNull(HistoryLog.decode("""{"id":1,"t":2,"k":"voice"}"""))
    }
}
