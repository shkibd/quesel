package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProvidersTest {
    @Test
    fun everyStoredIdRoundTrips() {
        for (p in TextEngine.entries) assertEquals(p, TextEngine.of(p.id))
        for (p in ImageProvider.entries) assertEquals(p, ImageProvider.of(p.id))
        for (p in Translator.entries) assertEquals(p, Translator.of(p.id))
        assertEquals(listOf("google", "bing", "yandex", "tineye", "custom"), ImageProvider.entries.map { it.id })
        assertEquals(listOf("local", "deepl", "google", "microsoft", "libretranslate", "ai"), Translator.entries.map { it.id })
    }

    @Test
    fun unknownAndEmptyIdsParseToNull() {
        for (id in listOf(null, "", "Google", "unknown")) {
            assertNull(TextEngine.of(id))
            assertNull(ImageProvider.of(id))
            assertNull(Translator.of(id))
        }
    }

    @Test
    fun onlyTheProvidersThatSupportWordsHaveAQueryParameter() {
        assertEquals("q", ImageProvider.GOOGLE.queryParam)
        assertEquals("q", ImageProvider.BING.queryParam)
        assertEquals("text", ImageProvider.YANDEX.queryParam)
        assertNull(ImageProvider.TINEYE.queryParam)
        assertNull(ImageProvider.CUSTOM.queryParam)
    }
}
