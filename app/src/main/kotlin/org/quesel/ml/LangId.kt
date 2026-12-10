package org.quesel.ml

import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import org.quesel.App
import org.quesel.runSafely
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge

/** On-device language identification by the platform TextClassifier (no model shipped). */
object LangId {
    /**
     * The catalogue's language id for [locale]. Chinese needs its script: `zh` is the Simplified
     * pack, Traditional text has its own model and must not be routed to Simplified.
     */
    private fun code(locale: java.util.Locale): String {
        val language = when (locale.language) { "iw" -> "he"; "in" -> "id"; else -> locale.language }
        if (language != "zh") return language
        val hant = locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))
        return if (hant) "zh-Hant" else "zh"
    }

    /** A classifier that is absent or fails answers nothing, which is the same as "not sure". */
    private fun hypotheses(text: String): TextLanguage? = if (!org.quesel.Prefs.textClassifier) null else runSafely {
        val tc = App.instance.getSystemService(TextClassificationManager::class.java).textClassifier
        tc.detectLanguage(TextLanguage.Request.Builder(text.take(500)).build())
    }.getOrNull()

    /** Languages by text (it cannot change): screen text, so small; cleared with the models and the history. */
    private const val NONE = ""
    private val cache = LruCache<String, String>(300)
    fun clearCache() = cache.clear()

    fun detect(text: String): String? {
        if (!org.quesel.Prefs.textClassifier) return null // turned off: do not answer from the cache
        val key = text.take(500); cache.get(key)?.let { return it.ifEmpty { null } }
        val res = hypotheses(text)
        val language = if (res == null || res.localeHypothesisCount == 0) null else res.getLocale(0).let { loc ->
            if (res.getConfidenceScore(loc) < 0.3f) null else code(loc.toLocale())
        }
        cache.put(key, language ?: NONE)
        return language
    }

    /**
     * Whether [language] is a fair reading of [text] beside the classifier's own first answer:
     * its confidence at least [share] of the first one's. Close languages (Polish, Czech,
     * Slovak) score near each other on a single line of text.
     */
    fun plausible(text: String, language: String, share: Float = 0.3f): Boolean {
        val res = hypotheses(text) ?: return false
        if (res.localeHypothesisCount == 0) return false
        val top = res.getConfidenceScore(res.getLocale(0))
        return (0 until res.localeHypothesisCount).map { res.getLocale(it) }
            .any { code(it.toLocale()) == language && res.getConfidenceScore(it) >= share * top }
    }

    /**
     * The likeliest of [candidates] for [text], however unsure: for text too short to identify
     * (a one-word caption) when only some languages can be translated. Falls back to the only
     * candidate written in the text's script, as Polish is the only Latin choice among pl and ru.
     */
    fun likeliest(text: String, candidates: Set<String>): String? {
        if (candidates.isEmpty()) return null
        hypotheses(text)?.let { res ->
            (0 until res.localeHypothesisCount).map { res.getLocale(it) }
                .firstOrNull { code(it.toLocale()) in candidates && res.getConfidenceScore(it) > 0.01f }
                ?.let { return code(it.toLocale()) }
        }
        val script = ScriptMerge.dominant(text) ?: return null
        return candidates.filter { scriptOf(it) == script }.singleOrNull()
    }

    /** The script a language is written in, for the languages the translation packs cover. */
    private fun scriptOf(lang: String): Script = when (lang) {
        "ru", "uk", "be", "bg", "mk", "sr", "kk", "ky", "mn", "tg" -> Script.CYRILLIC
        "el" -> Script.GREEK
        "ar", "fa", "ur", "ug" -> Script.ARABIC
        "hi", "mr", "ne" -> Script.DEVANAGARI
        "ko" -> Script.KOREAN
        "ja", "zh", "zh-Hant" -> Script.CJK
        "th" -> Script.THAI
        else -> Script.LATIN
    }
}
