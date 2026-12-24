package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeatureTest {
    @Test
    fun everyStoredKeyRoundTrips() {
        for (f in Feature.entries) assertEquals(f, Feature.of(f.key))
        for (p in Policy.entries) assertEquals(p, Policy.of(p.wire))
        assertEquals(listOf("search", "image", "translate", "ai", "models", "ocr", "sound"), Feature.entries.map { it.key })
        assertEquals(listOf("off", "wifi", "any"), Policy.entries.map { it.wire })
    }

    @Test
    fun unknownAndEmptyValuesParseToNull() {
        assertNull(Feature.of(null))
        assertNull(Feature.of(""))
        assertNull(Feature.of("Search"))
        assertNull(Feature.of("searx"))
        assertNull(Policy.of(null))
        assertNull(Policy.of(""))
        assertNull(Policy.of("Any"))
        assertNull(Policy.of("always"))
    }
}
