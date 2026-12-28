package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.langid.Cld3
import org.quesel.core.langid.Cld3Model
import org.quesel.core.ocr.ScriptMerge
import java.io.File

/** Whole screens read by the bundled CLD3 model; skipped when the build has no path to it. */
class ScreenLanguagesTest {
    private val known = setOf("cs", "da", "de", "en", "es", "fr", "it", "ja", "ms", "nl", "pl", "pt", "ro", "ru", "sk", "tl", "uk", "zh")

    private val cld3: Cld3 by lazy {
        val path = System.getProperty("quesel.langidAsset")
        assumeTrue("quesel.langidAsset is not set", path != null)
        val file = File(requireNotNull(path))
        assumeTrue("CLD3 asset missing: $file", file.isFile)
        Cld3(file.inputStream().use { Cld3Model.read(it) })
    }

    private fun read(texts: List<String>, target: String): ScreenLanguages.Result {
        val blocks = texts.map { t ->
            val guesses = cld3.rank(t, 32)
            val letters = t.count { it.isLetter() }
            val first = guesses.first().let { TranslationLanguages.Answer(it.language, it.probability, it.reliable) }
            ScreenLanguages.Block(letters, TranslationLanguages.own(letters, first), ScriptMerge.dominant(t), guesses.associate { it.language to it.probability })
        }
        return ScreenLanguages.of(blocks, requireNotNull(ScreenLanguages.page(blocks, known)), target, known)
    }

    private val english = ("Settings,Save,Cancel,Edit,My account,Back,Clear,Close,Search,New,File,Home,Login,Copy,Next,Reset,Delete," +
        "Help,Translate,Open,Share,Done,Continue,OK,Remove,Default,Previous,Reorder,Start,Clear all,Stop,Menu,Sign in,Log out," +
        "Notifications,Privacy").split(",")
    private val menu = listOf("Network & internet", "Connected devices", "Notification history", "Battery percentage", "Sound & vibration",
        "Wallpaper & style", "Accessibility", "Security & privacy", "Emergency contacts", "Digital wellbeing", "About emulated device")
    private val german = listOf("Netzwerk und Internet", "Verbundene Geräte", "Benachrichtigungen", "Akku", "Speicher", "Ton und Vibration",
        "Anzeige und Berührung", "Hintergrund und Design", "Bedienungshilfen", "Sicherheit und Datenschutz", "Standort")

    @Test
    fun aMenuInTheReadersLanguageIsLeftAlone() {
        // The labels a menu is made of were taken for Malay, Danish and French, and "translated".
        assertEquals(List(english.size) { "en" }, read(english, "en").languages)
        assertEquals(List(menu.size) { "en" }, read(menu, "en").languages)
        assertEquals(List(german.size) { "de" }, read(german, "de").languages)
    }

    @Test
    fun aForeignMenuIsForeignFromTheFirstLabelToTheLast() {
        val r = read(german, "en")
        assertEquals("de", r.main)
        assertEquals(List(german.size) { "de" }, r.languages)
    }

    @Test
    fun aParagraphInAnotherLanguageIsFoundAmongTheAppsOwnLabels() {
        val texts = menu + "Der Zug nach München fährt heute leider erst eine Stunde später ab."
        val r = read(texts, "en")
        assertEquals("de", r.main)
        assertEquals("de", r.languages.last())
        // "Network & internet" may go along: it is as good as German.
        assertEquals(List(menu.size - 1) { "en" }, r.languages.subList(1, menu.size))
    }

    @Test
    fun labelsInAnotherScriptAreStillForeign() {
        val r = read(listOf("This is a long English sentence about the weather today.", "Настройки", "設定", "Settings"), "en")
        assertEquals("en", r.languages[0])
        assertEquals("en", r.languages[3])
        assertEquals(listOf(true, true), listOf(r.languages[1], r.languages[2]).map { it != "en" })
    }

    @Test
    fun aForeignSentenceStaysForeignBesideEnglishButtons() {
        val r = read(listOf("Le chat est sur la table et il regarde par la fenêtre.", "Settings", "Save"), "en")
        assertEquals("fr", r.main)
        assertEquals("fr", r.languages[0])
    }

    @Test
    fun aScreenWithoutLettersHasNoLanguage() {
        assertNull(ScreenLanguages.page(listOf(ScreenLanguages.Block(0, null, null, emptyMap())), known))
        assertNull(ScreenLanguages.page(emptyList(), known))
    }
}
