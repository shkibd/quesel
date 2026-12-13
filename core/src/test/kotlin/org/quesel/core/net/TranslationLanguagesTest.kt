package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.langid.Cld3
import org.quesel.core.langid.Cld3Model
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge
import java.io.File

/**
 * Short labels follow the page unless they are written in another script (review 7 #3, replacing
 * review 6 B10's own guesses, which sent most English buttons of an English page to the translator).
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

    /** The app's rule: the block's dominant script against the page language's script. */
    private fun assign(texts: List<String>, letters: List<Int>, own: List<String?>, main: String?, cld3: Cld3): List<String?> {
        val page = main?.let(Script::forLanguage) ?: ScriptMerge.dominant(texts.joinToString(" "))
        return TranslationLanguages.assign(letters, own, main,
            plausible = { i -> main != null && plausible(cld3, texts[i], main) },
            otherScript = { i -> ScriptMerge.dominant(texts[i]).let { it != null && page != null && it != page } })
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

    @Test
    fun anEnglishPageWithButtonsSendsNothing() {
        // Review 7 #3's fixture: 28 of these 36 labels went to the online translator.
        val cld3 = model()
        val texts = listOf("This is an English page containing common action buttons and labels.") +
            ("Settings,Save,Cancel,Edit,My account,Back,Clear,Close,Search,New,File,Home,Login,Copy,Next,Reset,Delete," +
                "Help,Translate,Open,Share,Done,Continue,OK,Remove,Default,Previous,Reorder,Start,Clear all,Stop,Menu," +
                "Sign in,Log out,Notifications,Privacy").split(",")
        val (letters, own) = lettersAndAnswers(cld3, texts)
        val main = pageLanguage(cld3, texts, letters, own, "en")
        assertEquals("en", main)
        val langs = assign(texts, letters, own, main, cld3)
        assertEquals(emptyList<TranslationGroups.Group>(), TranslationGroups.split(langs, main, "en"))
    }

    @Test
    fun labelsInAnotherScriptAreStillTranslated() {
        val cld3 = model()
        val texts = listOf("This is a long English sentence about the weather today.", "Настройки", "設定", "Settings")
        val (letters, own) = lettersAndAnswers(cld3, texts)
        val main = pageLanguage(cld3, texts, letters, own, "en")
        assertEquals("en", main)
        val sent = TranslationGroups.split(assign(texts, letters, own, main, cld3), main, "en").flatMap { it.indices }.toSet()
        assertEquals(setOf(1, 2), sent)
    }

    @Test
    fun englishLabelsOnAFrenchPageGoWithThePage() {
        val cld3 = model()
        val texts = listOf("Le chat est sur la table et il regarde par la fenêtre.", "Settings", "Save", "Guten Morgen")
        val (letters, own) = lettersAndAnswers(cld3, texts)
        val main = pageLanguage(cld3, texts, letters, own, "en")
        assertEquals("fr", main)
        // One request with the page's language: a translator returns a word it does not know as it is.
        assertEquals(listOf("fr", "fr", "fr", "fr"), assign(texts, letters, own, main, cld3))
    }
}
