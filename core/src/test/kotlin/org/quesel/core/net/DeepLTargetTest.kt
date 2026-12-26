package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class DeepLTargetTest {
    @Test
    fun englishUsesBritishSpellingInTheListedRegions() {
        for (country in listOf("GB", "IE", "AU", "NZ", "IN", "ZA", "SG", "MT", "gb", "au")) {
            assertEquals("country $country", "EN-GB", DeepLTarget.target("en", country))
        }
        for (country in listOf("US", "CA", "DE", "FR", "BR", "PT", "", "us")) {
            assertEquals("country $country", "EN-US", DeepLTarget.target("en", country))
        }
    }

    @Test
    fun portugueseUsesBrazilOnlyForBrazil() {
        assertEquals("PT-BR", DeepLTarget.target("pt", "BR"))
        assertEquals("PT-BR", DeepLTarget.target("pt", "br"))
        for (country in listOf("PT", "AO", "MZ", "US", "")) {
            assertEquals("country $country", "PT-PT", DeepLTarget.target("pt", country))
        }
    }

    @Test
    fun otherLanguagesKeepTheirTwoLetterCode() {
        assertEquals("DE", DeepLTarget.target("de", "DE"))
        assertEquals("FR", DeepLTarget.target("fr", "FR"))
        assertEquals("ZH", DeepLTarget.target("zh", "CN"))
        assertEquals("JA", DeepLTarget.target("ja", "JP"))
    }

    @Test
    fun aSourceDeepLDoesNotKnowIsLeftToDeepL() {
        assertEquals("PL", DeepLTarget.source("pl"))
        assertEquals("NB", DeepLTarget.source("no"))
        assertEquals(null, DeepLTarget.source("ms"))
        assertEquals(null, DeepLTarget.source(null))
    }
}
