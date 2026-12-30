package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OverlayActionTest {
    @Test
    fun everyStoredValueRoundTrips() {
        for (a in ScreenAction.entries) assertEquals(a, ScreenAction.of(a.id))
        for (a in AfterSelection.entries) assertEquals(a, AfterSelection.of(a.wire))
        assertEquals(listOf("image", "transcribe", "translate", "chat"), ScreenAction.entries.map { it.id })
        assertEquals(listOf("text", "translate", "search_text", "image", "chat", "none"), AfterSelection.entries.map { it.wire })
    }

    @Test
    fun unknownAndEmptyValuesParseToNull() {
        for (s in listOf(null, "", "Image", "ocr", "longshot")) {
            assertNull(ScreenAction.of(s))
        }
        for (s in listOf(null, "", "Text", "read", "hold")) {
            assertNull(AfterSelection.of(s))
        }
    }
}
