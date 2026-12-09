package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppearanceTest {
    @Test
    fun everyStoredValueRoundTrips() {
        for (v in ThemeMode.entries) assertEquals(v, ThemeMode.of(v.wire))
        for (v in ThemeColor.entries) assertEquals(v, ThemeColor.of(v.wire))
        for (v in ThemeBackground.entries) assertEquals(v, ThemeBackground.of(v.wire))
        for (v in CaptureFilter.entries) assertEquals(v, CaptureFilter.of(v.wire))
        for (v in CapturePalette.entries) assertEquals(v, CapturePalette.of(v.wire))
        for (v in BubbleStyle.entries) assertEquals(v, BubbleStyle.of(v.wire))
        assertEquals(listOf("none", "glow", "dim", "grey", "sepia", "warm", "cool", "contrast", "invert", "tint"),
            CaptureFilter.entries.map { it.wire })
        assertEquals(listOf("prism", "aurora", "sunset", "ocean", "forest", "candy", "custom"),
            CapturePalette.entries.map { it.wire })
        assertEquals(listOf("wallpaper", "default", "blue", "teal", "green", "amber", "red", "pink", "custom"),
            ThemeColor.entries.map { it.wire })
    }

    @Test
    fun unknownAndEmptyValuesParseToNull() {
        for (s in listOf(null, "", "Glow", "unknown")) {
            assertNull(ThemeMode.of(s))
            assertNull(ThemeColor.of(s))
            assertNull(ThemeBackground.of(s))
            assertNull(CaptureFilter.of(s))
            assertNull(CapturePalette.of(s))
            assertNull(BubbleStyle.of(s))
        }
        assertNull(ThemeColor.of("purple"))
    }
}
