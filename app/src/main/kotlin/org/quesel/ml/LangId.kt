package org.quesel.ml

import android.os.Looper
import org.quesel.App
import org.quesel.runSafely
import org.quesel.core.langid.Cld3
import org.quesel.core.langid.Cld3Model
import org.quesel.core.langid.ChineseScript
import org.quesel.core.mt.MtLanguages
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge

/** On-device language identification by the CLD3 model shipped in the APK. */
object LangId {
    /**
     * The catalogue's id for an upstream CLD3 code. Romanised `*-Latn` variants are not the
     * base language, so they answer null; CLD3's `fil` is the catalogue's `tl`. CLD3 has one
     * Chinese model, so the text chooses Simplified or Traditional after it answers `zh`.
     */
    private fun code(cl3: String, text: String): String? {
        if (cl3 == "und" || cl3.endsWith("-Latn")) return null
        return when (val mapped = MtLanguages.code(cl3.substringBefore('-'))) {
            "fil" -> "tl"
            "zh" -> if (ChineseScript.isTraditional(text)) "zh-Hant" else "zh"
            else -> mapped
        }
    }

    /**
     * The model is 360 KB and read once, lazily. Every caller runs on App.bg or App.io; a main
     * thread caller gets no answer instead of loading the asset there.
     */
    private val holder = lazy {
        App.instance.assets.open("langid/cld3.bin").use { Cld3Model.read(it) }.let(::Cld3)
    }

    private fun cld3(): Cld3? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        return runSafely { holder.value }.getOrNull()
    }

    /** Languages by text (it cannot change): screen text, so small; cleared with the models and the history. */
    private const val NONE = ""
    private val cache = LruCache<String, String>(300)
    fun clearCache() = cache.clear()

    fun detect(text: String): String? {
        val key = text.take(500); cache.get(key)?.let { return it.ifEmpty { null } }
        val guess = cld3()?.rank(key, 1)?.firstOrNull()
        val language = if (guess == null || !guess.reliable || guess.probability < 0.3f) null else code(guess.language, key)
        cache.put(key, language ?: NONE)
        return language
    }

    /**
     * Whether [language] is a fair reading of [text] beside the classifier's own first answer:
     * its confidence at least [share] of the first one's. Close languages (Polish, Czech,
     * Slovak) score near each other on a single line of text.
     */
    fun plausible(text: String, language: String, share: Float = 0.3f): Boolean {
        val guesses = cld3()?.rank(text, 32) ?: return false
        val top = guesses.firstOrNull()?.probability ?: return false
        return guesses.any { code(it.language, text) == language && it.probability >= share * top }
    }

    /**
     * The likeliest of [candidates] for [text], however unsure: for text too short to identify
     * (a one-word caption) when only some languages can be translated. Falls back to the only
     * candidate written in the text's script, as Polish is the only Latin choice among pl and ru.
     */
    fun likeliest(text: String, candidates: Set<String>): String? {
        if (candidates.isEmpty()) return null
        cld3()?.rank(text, 32)
            ?.firstOrNull { code(it.language, text) in candidates && it.probability > 0.01f }
            ?.let { return code(it.language, text) }
        val script = ScriptMerge.dominant(text) ?: return null
        return candidates.filter { Script.forLanguage(it) == script }.singleOrNull()
    }
}
