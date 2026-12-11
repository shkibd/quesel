package org.quesel.core.ocr

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadFilterTest {
    @Test fun dropsLowConfidence() {
        assertFalse(ReadFilter.keep("Settings", 0.49f))
    }

    @Test fun shortLinesNeedHighConfidence() {
        assertFalse(ReadFilter.keep("ok", 0.7f))
        assertTrue(ReadFilter.keep("ok", 0.9f))
        assertTrue(ReadFilter.keep("Wi-Fi", 0.6f))
    }

    @Test fun dropsRowOfRoundIconsReadAsZeros() {
        // The OnePlus 6T home screen dock: five round icons read as "00000" at 0.574.
        assertFalse(ReadFilter.keep("00000", 0.574f))
        assertFalse(ReadFilter.keep("0 o O 0", 0.7f))
        assertFalse(ReadFilter.keep("°°°", 0.6f))
    }

    @Test fun keepsConfidentRingsAndMixedText() {
        assertTrue(ReadFilter.keep("000", 0.9f))
        assertTrue(ReadFilter.keep("1000", 0.6f))
        assertTrue(ReadFilter.keep("Zoo", 0.6f))
        assertTrue(ReadFilter.keep("00:00", 0.6f))
    }

    @Test fun ringsOnlyNeedsARing() {
        assertFalse(ReadFilter.ringsOnly("   "))
        assertTrue(ReadFilter.ringsOnly("0 0"))
        assertFalse(ReadFilter.ringsOnly("0a0"))
    }
}
