package org.quesel.ml

import android.os.Looper
import org.quesel.App
import org.quesel.runSafely
import org.quesel.core.langid.Cld3
import org.quesel.core.langid.Cld3Model
import org.quesel.core.langid.ChineseScript
import org.quesel.core.ml.LruCache
import org.quesel.core.langid.Guess
import org.quesel.core.mt.MtLanguages
import org.quesel.core.net.TranslationLanguages
import org.quesel.core.net.WrittenLanguages
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge
import java.util.Collections

/** On-device language identification by the CLD3 model shipped in the APK. */
object LangId {
    /** CLD3's whole-text ranking is cheap; the cache keeps its first 32 answers per text. */
    private const val MAX_TEXT = 500
    private const val TOP_GUESSES = 32

    /** Same prefix as joining the untranslated blocks, including the spaces around empty ones. */
    internal fun sample(texts: List<String>, langs: List<String?>, target: String): String = buildString {
        var first = true
        for (i in texts.indices) {
            if (langs[i] == target) continue
            if (!first) append(' ')
            first = false
            val text = texts[i]
            append(text, 0, minOf(text.length, MAX_TEXT - length))
            if (length == MAX_TEXT) break
        }
    }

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
    private val cache = LruCache<String, List<Guess>>(300)

    /** Guards [cache] and [cacheGeneration] together, so a clear and a late insert cannot interleave. */
    private val cacheLock = Any()
    private var cacheGeneration = 0

    fun clearCache() = synchronized(cacheLock) { cacheGeneration++; cache.clear() }

    private fun ranking(key: String): List<Guess>? {
        cache.get(key)?.let { return it }
        val generation = synchronized(cacheLock) { cacheGeneration }
        val guesses = cld3()?.rank(key, TOP_GUESSES) ?: return null
        if (guesses.isEmpty()) return null
        // One immutable snapshot: the cached list is never changed after it is published.
        val snapshot = Collections.unmodifiableList(ArrayList(guesses))
        // A clear while the model ran owns the cache: a result computed before it must not return.
        synchronized(cacheLock) { if (generation == cacheGeneration) cache.put(key, snapshot) }
        return snapshot
    }

    /**
     * The likeliest of [chances] for [text], however short, or null when there is no answer. The
     * probability is not filtered: the length-aware rule in [TranslationLanguages.own] decides
     * whether an answer is good enough.
     */
    fun answer(text: String, chances: Map<String, Float> = chances(text)): TranslationLanguages.Answer? {
        val (language, probability) = chances.maxByOrNull { it.value } ?: return null
        return TranslationLanguages.Answer(language, probability, ranking(text.take(MAX_TEXT))?.firstOrNull()?.reliable == true)
    }

    /**
     * How likely the classifier finds each language that uses the letters of [text]; empty when it
     * has no answer. [kana]: there is some on the screen.
     */
    fun chances(text: String, kana: Boolean = WrittenLanguages.kana(listOf(text))): Map<String, Float> {
        val key = text.take(MAX_TEXT)
        val out = HashMap<String, Float>()
        ranking(key)?.forEach { g -> code(g.language, key)?.let { out[it] = (out[it] ?: 0f) + g.probability } }
        return WrittenLanguages.of(out, ScriptMerge.dominant(key), kana)
    }

    /**
     * The likeliest of [candidates] for [text], however unsure: for text too short to identify
     * (a one-word caption) when only some languages can be translated. Falls back to the only
     * candidate written in the text's script, as Polish is the only Latin choice among pl and ru.
     */
    fun likeliest(text: String, candidates: Set<String>): String? {
        if (candidates.isEmpty()) return null
        val key = text.take(MAX_TEXT)
        chances(key).filter { it.key in candidates && it.value > 0.01f }.maxByOrNull { it.value }?.let { return it.key }
        val script = ScriptMerge.dominant(key) ?: return null
        return candidates.filter { Script.forLanguage(it) == script }.singleOrNull()
    }
}
