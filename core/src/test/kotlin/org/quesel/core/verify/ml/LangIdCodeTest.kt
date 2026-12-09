package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/**
 * Review finding 16: `LangId.code` lost the Chinese script, so Traditional text was routed to
 * `bt-zh-Hans-en`. `LangId` itself is Android code; the language mapping and the catalogue
 * router are copied here to compare the old and the new behaviour on the JVM.
 */
class LangIdCodeTest {
    /** The base implementation (17d54e6 ml/Local.kt). */
    private fun oldCode(language: String) = if (language == "iw") "he" else if (language == "in") "id" else language

    // ---- copied from app/src/main/kotlin/org/quesel/ml/LangId.kt ----
    private fun newCode(locale: Locale): String {
        val language = when (locale.language) { "iw" -> "he"; "in" -> "id"; else -> locale.language }
        if (language != "zh") return language
        val hant = locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))
        return if (hant) "zh-Hant" else "zh"
    }

    private fun scriptOf(lang: String): String = when (lang) {
        "ru", "uk", "be", "bg", "mk", "sr", "kk", "ky", "mn", "tg" -> "cyrillic"
        "el" -> "greek"
        "ar", "fa", "ur", "ug" -> "arabic"
        "hi", "mr", "ne" -> "devanagari"
        "ko" -> "korean"
        "ja", "zh", "zh-Hant" -> "cjk"
        "th" -> "thai"
        else -> "latin"
    }

    private class Rec(val id: String, val src: String?, val tgt: String)

    // ---- copied from app/src/main/kotlin/org/quesel/ml/LocalMt.kt route() ----
    private fun route(src: String?, tgt: String, packs: List<Rec>, installed: (String) -> Boolean): List<String>? {
        fun has(s: String, t: String): String? {
            packs.firstOrNull { it.src == s && it.tgt == t && installed(it.id) }?.let { return it.id }
            // Traditional text with only the Simplified source pack still translates through it.
            if (s == "zh-Hant") packs.firstOrNull { it.src == "zh" && it.tgt == t && installed(it.id) }?.let { return it.id }
            return null
        }
        val anyEn = packs.firstOrNull { it.src == "*" && it.tgt == "en" && installed(it.id) }?.id
        if (src != null) has(src, tgt)?.let { return listOf(it) }
        val toEn = if (src == "en") null else (src?.let { has(it, "en") } ?: anyEn)
        if (tgt == "en") return toEn?.let { listOf(it) }
        val fromEn = has("en", tgt) ?: return null
        return if (src == "en") listOf(fromEn) else toEn?.let { listOf(it, fromEn) }
    }

    private val chinese = listOf(
        Rec("bt-zh-Hans-en", "zh", "en"),
        Rec("bt-zh-Hant-en", "zh-Hant", "en"),
    )

    @Test
    fun everyNonChineseLanguageMapsAsBefore() {
        for (language in listOf("en", "de", "fr", "pl", "ja", "ko", "ru", "he", "id", "iw", "in")) {
            assertEquals(language, oldCode(language), newCode(Locale(language)))
        }
    }

    @Test
    fun legacyCodesStillMapToHebrewAndIndonesian() {
        assertEquals("he", newCode(Locale("iw")))
        assertEquals("id", newCode(Locale("in")))
    }

    @Test
    fun traditionalChineseKeepsItsScript() {
        // The old code returned the bare language for every Locale, so Hant was indistinguishable.
        assertEquals("zh", oldCode("zh"))
        assertEquals("zh", newCode(Locale.Builder().setLanguage("zh").setScript("Hans").build()))
        assertEquals("zh-Hant", newCode(Locale.Builder().setLanguage("zh").setScript("Hant").build()))
        // The classifier often omits the script; the region is then the only clue.
        assertEquals("zh-Hant", newCode(Locale("zh", "TW")))
        assertEquals("zh-Hant", newCode(Locale("zh", "HK")))
        assertEquals("zh", newCode(Locale("zh", "CN")))
        assertEquals("zh", newCode(Locale("zh", "SG")))
    }

    @Test
    fun aTraditionalLocaleNowSelectsTheHantPack() {
        assertEquals(listOf("bt-zh-Hans-en"), route("zh", "en", chinese) { true })
        assertEquals(listOf("bt-zh-Hant-en"), route(newCode(Locale("zh", "TW")), "en", chinese) { true })
    }

    @Test
    fun traditionalTextFallsBackToTheHansModelWhenThatIsAllThatIsInstalled() {
        // The orchestrator kept a Hans fallback for Traditional text when the Hant pack is not
        // installed: it is the wrong script but better than no translation at all.
        assertEquals(listOf("bt-zh-Hans-en"), route("zh", "en", chinese) { it == "bt-zh-Hans-en" })
        assertEquals(listOf("bt-zh-Hans-en"), route("zh-Hant", "en", chinese) { it == "bt-zh-Hans-en" })
    }

    @Test
    fun bothChineseScriptsAreCjkForTheScriptFallback() {
        assertEquals("cjk", scriptOf("zh"))
        assertEquals("cjk", scriptOf("zh-Hant"))
        assertEquals("cyrillic", scriptOf("ru"))
        assertEquals("latin", scriptOf("pl"))
    }
}
