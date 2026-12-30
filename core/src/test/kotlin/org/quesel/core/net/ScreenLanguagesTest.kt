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
            val letters = t.count { it.isLetter() }; val script = ScriptMerge.dominant(t)
            val chances = WrittenLanguages.of(guesses.associate { it.language to it.probability }, script, WrittenLanguages.kana(texts))
            val first = chances.maxByOrNull { it.value }?.let { TranslationLanguages.Answer(it.key, it.value, guesses.first().reliable) }
            ScreenLanguages.Block(letters, TranslationLanguages.own(letters, first), script, chances)
        }
        val likely = setOf(target) + models
        val r = ScreenLanguages.of(blocks, requireNotNull(ScreenLanguages.page(blocks, known, likely)), target, known, likely)
        offered = ScreenLanguages.certain(blocks, r.languages, likely)
        return r
    }

    /** The languages of the last screen that a model may be offered for. */
    private var offered = emptySet<String>()
    private val models = setOf("de")

    @Test
    fun oneWordAsksForNoModel() {
        // It was taken for Finnish on an English settings page.
        assertEquals(listOf("en"), read(listOf("Overlay"), "en").languages)
        assertEquals("en", read(listOf("Overlay") + menu, "en").main)
        assertEquals(emptySet<String>(), offered - "en")
    }

    @Test
    fun namesAndFiguresAskForNoModel() {
        read(listOf("JPN: 1 million", "UK: 900,000", "GER: 1.25 million", "FRA: 1 million", "CAN: 1 million", "NLD: 175,000", "SPA: 400,000"), "en")
        assertEquals(emptySet<String>(), offered - "en")
        read(listOf("Nothing", "vivo", "Meizu", "Ulefone", "Alcatel", "ZTE", "RugOne", "Umidigi", "ZEED", "Oscal", "Hotwav", "Micromax", "Infinix"), "en")
        assertEquals(emptySet<String>(), offered - "en")
    }

    @Test
    fun aSentenceWithoutAModelIsOfferedOne() {
        read(listOf("Le chat est sur la table et il regarde par la fenêtre."), "en")
        assertEquals(setOf("fr"), offered)
        read(menu + "Le nouveau musée ouvrira ses portes au printemps prochain, a annoncé la ville de Lyon mardi. L'entrée sera gratuite.", "en")
        assertEquals(setOf("fr"), offered - "en")
    }

    @Test
    fun lettersRuleOutLanguagesWrittenInOthers() {
        val r = WrittenLanguages.of(mapOf("uk" to 0.6f, "zh" to 0.2f, "he" to 0.1f, "pl" to 0.1f), Script.LATIN)
        assertEquals(mapOf("pl" to 0.1f), r)
        assertEquals(setOf("ja"), WrittenLanguages.of(mapOf("zh" to 0.9f, "ja" to 0.1f), Script.CJK, kana = true).keys)
        assertEquals(setOf("hr"), WrittenLanguages.of(mapOf("bs" to 0.6f, "hr" to 0.4f), Script.LATIN).keys)
        assertEquals(emptyMap<String, Float>(), WrittenLanguages.of(mapOf("ru" to 1f), Script.LATIN))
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
