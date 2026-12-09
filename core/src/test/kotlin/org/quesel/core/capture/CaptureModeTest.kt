package org.quesel.core.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureModeTest {
    @Test
    fun everyStoredValueRoundTrips() {
        for (m in CaptureMode.entries) assertEquals(m, CaptureMode.of(m.pref))
        assertEquals(listOf("default", "select", "text", "translate"), CaptureMode.entries.map { it.pref })
    }

    @Test
    fun unknownAndEmptyValuesParseToNull() {
        assertNull(CaptureMode.of(null))
        assertNull(CaptureMode.of(""))
        assertNull(CaptureMode.of("Text"))
        assertNull(CaptureMode.of("longshot"))
    }

    @Test
    fun tileActionsKeepTheirStoredIdsAndModes() {
        for (a in TileAction.entries) {
            assertEquals(a, TileAction.of(a.id))
            assertEquals(a.id, a.mode.pref)
        }
        assertEquals(TileAction.TEXT, TileAction.of("text"))
        assertNull(TileAction.of("default")) // the tile arrays never offer the overlay's own mode
        assertNull(TileAction.of(null))
        assertNull(TileAction.of(""))
        assertNull(TileAction.of("longshot"))
    }
}
