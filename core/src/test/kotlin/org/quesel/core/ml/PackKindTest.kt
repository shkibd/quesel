package org.quesel.core.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackKindTest {
    @Test
    fun everyCatalogueIdRoundTrips() {
        for (k in PackKind.entries) assertEquals(k, PackKind.of(k.id))
        assertEquals(listOf("mt", "ocr-det", "ocr-det-v6", "ocr-rec", "ocr-rec-v6", "vision"), PackKind.entries.map { it.id })
    }

    @Test
    fun onlyTextRecognitionKindsAreOcr() {
        assertTrue(PackKind.OCR_DET.ocr)
        assertTrue(PackKind.OCR_DET_V6.ocr)
        assertTrue(PackKind.OCR_REC.ocr)
        assertTrue(PackKind.OCR_REC_V6.ocr)
        assertFalse(PackKind.MT.ocr)
        assertFalse(PackKind.VISION.ocr)
    }

    @Test
    fun unknownAndEmptyIdsParseToNull() {
        assertNull(PackKind.of(null))
        assertNull(PackKind.of(""))
        assertNull(PackKind.of("MT"))
        assertNull(PackKind.of("ocr-det-v7"))
    }
}
