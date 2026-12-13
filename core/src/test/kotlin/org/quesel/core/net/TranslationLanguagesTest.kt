package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.langid.Cld3
import org.quesel.core.langid.Cld3Model
import java.io.File

/**
 * Review 6 B10: a short English label on a French page must keep its own language instead of
 * being sent to the translator as French, while a short foreign phrase is still translated.
 * The model-backed cases read the bundled CLD3 asset and skip when the build has no path to it.
 */
class TranslationLanguagesTest {
    private fun model(): Cld3 {
        val path = System.getProperty("quesel.langidAsset")
        assumeTrue("quesel.langidAsset is not set", path != null)
        val file = File(requireNotNull(path))
        assumeTrue("CLD3 asset missing: $file", file.isFile)
        return Cld3(file.inputStream().use { Cld3Model.read(it) })
    }

    private fun answer(cld3: Cld3, text: String): TranslationLanguages.Answer {
        val guess = cld3.rank(text, 1).first()
        return TranslationLanguages.Answer(guess.language, guess.probability, guess.reliable)
    }

    private fun lettersAndAnswers(cld3: Cld3, texts: List<String>): Pair<List<Int>, List<String?>> {
        val letters = texts.map { text -> text.count { it.isLetter() } }
        return letters to texts.indices.map { i -> TranslationLanguages.own(letters[i], answer(cld3, texts[i])) }
    }

    /** What the app's `LangId.plausible` does, on the model's own ranking. */
    private fun plausible(cld3: Cld3, text: String, language: String, share: Float = 0.3f): Boolean {
        val guesses = cld3.rank(text, 32)
        val top = guesses.firstOrNull()?.probability ?: return false
        return guesses.any { it.language == language && it.probability >= share * top }
    }

    private fun pageLanguage(cld3: Cld3, texts: List<String>, letters: List<Int>, own: List<String?>, target: String): String? {
        val whole = texts.joinToString(" ")
        return TranslationLanguages.main(letters, own, target)
            ?: TranslationLanguages.own(whole.count { it.isLetter() }, answer(cld3, whole))
    }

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
    fun aShortLabelBeforeTheFirstSentenceDoesNotDecideThePage() {
        // "Settings" first: only the long French sentence votes for the page's language.
        assertEquals("fr", TranslationLanguages.main(listOf(8, 42), listOf("ms", "fr"), "en"))
        assertEquals("fr", TranslationLanguages.main(listOf(8, 42), listOf("ms", "fr"), "de"))
    }

    @Test
    fun aBlockWithoutAnAnswerTakesThePageLanguage() {
        assertEquals(listOf("fr", "fr", "en"), TranslationLanguages.assign(listOf(null, null, "en"), "fr") { false })
    }

    @Test
    fun aCloseLanguageMisreadStillGoesWithThePage() {
        assertEquals(listOf("pl", "pl", "pl"), TranslationLanguages.assign(listOf("cs", "sk", "pl"), "pl") { true })
        assertEquals(listOf("cs", "sk", "pl"), TranslationLanguages.assign(listOf("cs", "sk", "pl"), "pl") { false })
    }

    @Test
    fun aShortAnswerInTheTargetIsLeftOutOfTheTranslation() {
        val own = listOf(TranslationLanguages.own(8, TranslationLanguages.Answer("en", 0.9f, false)))
        assertEquals(listOf("en"), own)
        assertEquals(emptyList<TranslationGroups.Group>(), TranslationGroups.split(own, "fr", "en"))
    }

    @Test
    fun theReviewPageKeepsItsEnglishLabelsOutOfFrench() {
        val cld3 = model()
        val texts = listOf(
            "Le chat est sur la table et il regarde par la fenêtre.",
            "Settings", "Save", "Cancel", "My account",
        )
        val (letters, own) = lettersAndAnswers(cld3, texts)
        val main = pageLanguage(cld3, texts, letters, own, "en")
        assertEquals("fr", main)
        for (i in 1 until texts.size) {
            assertNotNull("no own language for ${texts[i]}", own[i])
            assertNotEquals("${texts[i]} was pulled into French", "fr", own[i])
        }
        val langs = TranslationLanguages.assign(own, main) { i -> main != null && plausible(cld3, texts[i], main) }
        assertEquals(own, langs)
        val groups = TranslationGroups.split(langs, main, "en")
        assertEquals(listOf(TranslationGroups.Group("fr", listOf(0))), groups.filter { it.source == "fr" })
        // The labels go to the provider to detect, not into the page's fixed-source request.
        assertEquals(listOf(1, 2, 3, 4), groups.single { it.source == null }.indices)
        // A provider that detects the labels as English, as they are, returns them unchanged.
        val out = TranslationGroups.translate(texts, groups) { source, batch ->
            if (source == null) batch else batch.map { "The cat is on the table and looks out of the window." }
        }
        for (i in 1 until texts.size) assertEquals(texts[i], out[i])
        assertNotEquals(texts[0], out[0])
    }

    @Test
    fun shortForeignPhrasesAreStillTranslated() {
        val cld3 = model()
        val texts = listOf(
            "Le chat est sur la table et il regarde par la fenêtre.",
            "Merci beaucoup", "Guten Morgen",
        )
        val (letters, own) = lettersAndAnswers(cld3, texts)
        val main = pageLanguage(cld3, texts, letters, own, "en")
        assertEquals("fr", main)
        assertNotNull("no own language for Guten Morgen", own[2])
        assertNotEquals("Guten Morgen was pulled into French", "fr", own[2])
        val langs = TranslationLanguages.assign(own, main) { i -> main != null && plausible(cld3, texts[i], main) }
        val groups = TranslationGroups.split(langs, main, "en")
        val sent = groups.flatMap { it.indices }.toSet()
        assertTrue("Merci beaucoup was not sent", 1 in sent)
        assertTrue("Guten Morgen was not sent", 2 in sent)
        val translated = mapOf("Merci beaucoup" to "Thank you very much", "Guten Morgen" to "Good morning")
        val out = TranslationGroups.translate(texts, groups) { _, batch ->
            batch.map { translated[it] ?: "The cat is on the table and looks out of the window." }
        }
        assertEquals("Thank you very much", out[1])
        assertEquals("Good morning", out[2])
    }

    @Test
    fun theSameLabelsAreTranslatedWhenTheTargetIsFrench() {
        val cld3 = model()
        val texts = listOf("Le chat est sur la table et il regarde par la fenêtre.", "Settings", "Save")
        val (letters, own) = lettersAndAnswers(cld3, texts)
        val main = pageLanguage(cld3, texts, letters, own, "fr")
        assertEquals("fr", main)
        val langs = TranslationLanguages.assign(own, main) { i -> main != null && plausible(cld3, texts[i], main) }
        val groups = TranslationGroups.split(langs, main, "fr")
        // The French sentence is already the target; the English labels are foreign and are sent.
        assertTrue(groups.none { 0 in it.indices })
        assertEquals(listOf(1, 2), groups.single { it.source == null }.indices)
        val french = mapOf("Settings" to "Paramètres", "Save" to "Enregistrer")
        val out = TranslationGroups.translate(texts, groups) { _, batch -> batch.map { french[it] ?: it } }
        assertEquals("Paramètres", out[1])
        assertEquals("Enregistrer", out[2])
    }

    @Test
    fun aShortGermanPhraseOnAnEnglishPageIsSentForTranslation() {
        val cld3 = model()
        val texts = listOf("This is a long English sentence about the weather today.", "Guten Morgen")
        val (letters, own) = lettersAndAnswers(cld3, texts)
        val main = pageLanguage(cld3, texts, letters, own, "en")
        assertEquals("en", main)
        assertNotNull("no own language for Guten Morgen", own[1])
        assertNotEquals("Guten Morgen was pulled into English", "en", own[1])
        val langs = TranslationLanguages.assign(own, main) { i -> main != null && plausible(cld3, texts[i], main) }
        assertEquals(listOf(TranslationGroups.Group(null, listOf(1))), TranslationGroups.split(langs, main, "en"))
    }
}
