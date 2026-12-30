package org.quesel.core.net

import org.quesel.core.ocr.Script

/**
 * What the classifier's answers for a text leave once its letters are looked at. The classifier
 * may take Latin capitals for Ukrainian or Chinese, and it splits its answer between languages
 * that are written alike; both make a language look likely that is not on the screen at all.
 */
object WrittenLanguages {
    /** Neither has a [Script] of its own, so [Script.forLanguage] answers Latin for them. */
    private val OWN_LETTERS = setOf("he", "yi", "bn", "ta", "te", "kn", "ml", "gu", "pa", "hy", "ka", "am", "km", "lo", "my", "si")

    /** Pairs a few words cannot tell apart, the rarer one first. */
    private val ALIKE = listOf("bs" to "hr", "ms" to "id")
    private const val HALF_SURE = 0.1f
    /** Less than this left for the letters of the text says nothing. */
    private const val LEAST = 0.02f

    fun possible(language: String, script: Script?): Boolean =
        script == null || language !in OWN_LETTERS && Script.forLanguage(language) == script

    /** Kana is only Japanese: with it on the [page], a line of characters alone is Japanese too. */
    fun kana(page: Iterable<String>): Boolean = page.any { t -> t.any { it in '\u3041'..'\u30fe' } }

    /** [chances] of a text in [script], for the languages it can be written in. What the others had stays doubt. */
    fun of(chances: Map<String, Float>, script: Script?, kana: Boolean = false): Map<String, Float> {
        val out = chances.filterKeys { possible(it, script) }.toMutableMap()
        val all = out.values.sum()
        if (all < LEAST) return emptyMap()
        if (kana && script == Script.CJK) return mapOf("ja" to all)
        for ((rare, common) in ALIKE) {
            val both = (out[rare] ?: 0f) + (out[common] ?: 0f)
            if (rare in out && (out[common] ?: 0f) > HALF_SURE * both) { out[common] = both; out -= rare }
        }
        return out
    }
}
