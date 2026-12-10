package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.mt.MtLanguages
import org.quesel.core.ocr.Script

class QuickSetupTest {
    @Test
    fun latinComesFirstThenThePhonesScripts() {
        assertEquals(listOf(Script.LATIN), QuickSetup.scripts(listOf("en", "pl", "de")))
        assertEquals(listOf(Script.LATIN, Script.CYRILLIC), QuickSetup.scripts(listOf("uk", "ru", "en")))
        assertEquals(listOf(Script.LATIN, Script.CJK, Script.KOREAN), QuickSetup.scripts(listOf("zh-Hant", "ja", "ko")))
        // Hebrew has no OCR model: nothing beyond Latin to offer.
        assertEquals(listOf(Script.LATIN), QuickSetup.scripts(listOf("he")))
    }

    @Test
    fun aTargetOtherThanEnglishNeedsOnlyTheEnglishPack() {
        assertEquals(listOf("en" to "pl"), QuickSetup.translations(listOf("pl", "de"), "pl"))
    }

    @Test
    fun englishAsTargetOffersThePhonesOtherLanguages() {
        assertEquals(listOf("es" to "en", "de" to "en"), QuickSetup.translations(listOf("en", "es", "de", "es"), "en"))
        assertEquals(emptyList<Pair<String, String>>(), QuickSetup.translations(listOf("en"), "en"))
    }

    @Test
    fun localeCodesMatchThePackCodes() {
        assertEquals("he", MtLanguages.code("iw"))
        assertEquals("id", MtLanguages.code("in"))
        assertEquals("no", MtLanguages.code("nb"))
        assertEquals("zh", MtLanguages.code("zh", "Hans", "TW"))
        assertEquals("zh-Hant", MtLanguages.code("zh", "", "HK"))
        assertEquals("zh-Hant", MtLanguages.code("zh", "Hant"))
        assertEquals("pl", MtLanguages.code("pl", "", "PL"))
    }
}
