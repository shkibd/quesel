package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineSettingsTest {
    @Test
    fun everyStoredValueRoundTrips() {
        for (a in Accel.entries) assertEquals(a, Accel.of(a.wire))
        for (s in OcrSpeed.entries) assertEquals(s, OcrSpeed.of(s.wire))
        for (e in OcrEngine.entries) assertEquals(e, OcrEngine.of(e.wire))
        assertEquals(listOf("cpu", "xnnpack", "nnapi"), Accel.entries.map { it.wire })
        assertEquals(listOf("fast", "balanced", "accurate"), OcrSpeed.entries.map { it.wire })
        assertEquals(listOf("classic", "quesel-ocr"), OcrEngine.entries.map { it.wire })
    }

    @Test
    fun unknownAndEmptyValuesParseToNull() {
        assertNull(Accel.of(null))
        assertNull(Accel.of(""))
        assertNull(Accel.of("CPU"))
        assertNull(Accel.of("gpu"))
        assertNull(OcrSpeed.of(null))
        assertNull(OcrSpeed.of(""))
        assertNull(OcrSpeed.of("Balanced"))
        assertNull(OcrSpeed.of("fastest"))
        assertNull(OcrEngine.of(null))
        assertNull(OcrEngine.of(""))
        assertNull(OcrEngine.of("Quesel OCR"))
        assertNull(OcrEngine.of("quesel-ocr-preview"))
    }
}
