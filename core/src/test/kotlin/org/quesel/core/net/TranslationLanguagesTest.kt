package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Short labels follow the page unless they are written in another script.
 */
class TranslationLanguagesTest {
    @Test
    fun aShortAnswerIsKeptOnlyAboveTheConfidenceFloor() {
        val short = TranslationLanguages.Answer("ms", 0.29f, false)
        assertNull(TranslationLanguages.own(8, short))
        assertEquals("ms", TranslationLanguages.own(8, short.copy(probability = 0.3f)))
    }

    @Test
    fun aLongBlockStillNeedsTheReliableFlag() {
        assertNull(TranslationLanguages.own(42, TranslationLanguages.Answer("pl", 0.9f, false)))
        assertEquals("pl", TranslationLanguages.own(42, TranslationLanguages.Answer("pl", 0.9f, true)))
        assertNull(TranslationLanguages.own(42, TranslationLanguages.Answer("pl", 0.2f, true)))
    }

    @Test
    fun aBlockWithoutAnAnswerTakesThePageLanguage() {
        assertEquals(listOf("fr", "fr", "en"),
            TranslationLanguages.assign(listOf(20, 20, 20), listOf(null, null, "en"), "fr", { false }, { false }))
    }

    @Test
    fun aCloseLanguageMisreadStillGoesWithThePage() {
        val letters = listOf(20, 20, 20)
        assertEquals(listOf("pl", "pl", "pl"), TranslationLanguages.assign(letters, listOf("cs", "sk", "pl"), "pl", { true }, { false }))
        assertEquals(listOf("cs", "sk", "pl"), TranslationLanguages.assign(letters, listOf("cs", "sk", "pl"), "pl", { false }, { false }))
    }

    @Test
    fun aShortLabelFollowsThePageUnlessItsScriptDiffers() {
        val letters = listOf(40, 8, 8)
        assertEquals(listOf("en", "en", "uk"),
            TranslationLanguages.assign(letters, listOf("en", "ms", "uk"), "en", { false }, { it == 2 }))
    }
}
