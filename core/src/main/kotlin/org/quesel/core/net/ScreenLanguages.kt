package org.quesel.core.net

import org.quesel.core.ocr.Script
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The language of a screen and of each of its texts, weighing all texts together.
 *
 * One label says almost nothing about its language, and a menu is made of labels: a few of them
 * read wrongly used to decide the page, so that half the labels of an English menu were
 * "translated" into English. Fifteen labels together say it reliably, the language the user
 * reads included. After that only two languages are in question for a label, the page's and the
 * other one on the screen, which the classifier tells apart far better than a hundred.
 */
object ScreenLanguages {
    /**
     * One text: its [letters], the language it was read as ([TranslationLanguages.own]), the
     * [script] it is written in, and how likely the classifier finds each language.
     */
    class Block(val letters: Int, val own: String?, val script: Script?, private val chances: Map<String, Float>) {
        private val top = chances.values.maxOrNull() ?: 0f
        fun chance(language: String) = chances[language] ?: 0f
        fun plausible(language: String) = top > 0f && chance(language) >= PLAUSIBLE * top
    }

    /** [main]: the language most of the foreign text is in, or the target when there is none. */
    class Result(val languages: List<String?>, val main: String?)

    /** The language of [known] that explains all the texts best, or null when they have no letters. */
    fun page(blocks: List<Block>, known: Set<String>): String? {
        val worded = blocks.filter { it.letters > 0 }
        if (worded.isEmpty()) return null
        return known.maxByOrNull { l -> worded.sumOf { sqrt(it.letters.toDouble()) * ln(it.chance(l) + FLOOR) } }
    }

    fun of(blocks: List<Block>, page: String, target: String, known: Set<String>): Result {
        val home = Script.forLanguage(page)
        val base = TranslationLanguages.assign(blocks.map { it.letters }, blocks.map { it.own }, page,
            // A third language has to come in a sentence: a label of the page's script is a misreading.
            plausible = { i -> blocks[i].let { it.plausible(page) || it.own != target && it.letters < SENTENCE && it.script == home } },
            otherScript = { i -> blocks[i].script.let { it != null && it != home } })
        val read = Script.forLanguage(target)
        fun foreignScript(b: Block) = b.script != null && b.script != read
        if (page != target) {
            // The app's own buttons around a foreign page.
            return Result(blocks.indices.map { i ->
                val b = blocks[i]
                if (base[i] == page && !foreignScript(b) && b.chance(target) > CLEARLY * (b.chance(page) + FLOOR)) target else base[i]
            }, page)
        }
        // On a page the user can read, a longer text has to show that there is something foreign.
        val sure = blocks.map { b ->
            b.own?.takeIf { it != target && it in known && b.letters >= TranslationLanguages.SHORT_LETTERS && b.chance(it) > SURE && b.chance(target) < HARDLY }
        }
        val other = sure.indices.filter { sure[it] != null }.groupBy { sure[it] }
            .maxByOrNull { (_, at) -> at.sumOf { blocks[it].letters } }?.key
        return Result(blocks.indices.map { i ->
            val b = blocks[i]
            when {
                sure[i] != null -> sure[i]
                other != null && b.chance(other) > PERHAPS * (b.chance(target) + FLOOR) -> other
                foreignScript(b) -> base[i]
                else -> target
            }
        }, other ?: target)
    }

    // Chosen on simulated screens of Android's own labels in 58 languages.
    private const val FLOOR = 0.01f
    private const val PLAUSIBLE = 0.3f
    private const val CLEARLY = 3f
    private const val PERHAPS = 1f
    private const val SURE = 0.9f
    private const val HARDLY = 0.02f
    private const val SENTENCE = 30
}
