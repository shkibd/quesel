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

    /**
     * The language of [known] that explains all the texts best, or null when they have no letters.
     * One of the [likely] ones, those the user reads or has a model for, needs no proof: a few
     * labels never outweigh it, a sentence does.
     */
    fun page(blocks: List<Block>, known: Set<String>, likely: Set<String> = emptySet()): String? {
        val worded = blocks.filter { it.letters > 0 }
        if (worded.isEmpty()) return null
        return known.maxByOrNull { l -> worded.sumOf { weight(it) * ln(it.chance(l) + FLOOR) } + if (l in likely) LIKELY else 0.0 }
    }

    /**
     * The languages in [languages] that [blocks] show beyond doubt, so that a model for them may
     * be offered. A page of names or one misread caption does not do that.
     */
    fun certain(blocks: List<Block>, languages: List<String?>, likely: Set<String>): Set<String> {
        val all = blocks.sumOf { it.letters }
        return languages.indices.groupBy { languages[it] }.filter { (l, at) ->
            if (l == null) return@filter false
            val here = at.map { blocks[it] }.filter { it.letters > 0 }
            val letters = here.sumOf { it.letters }
            val proof = here.sumOf { b -> weight(b) * ln((b.chance(l) + FLOOR) / ((likely - l).maxOfOrNull(b::chance) ?: 0f).plus(FLOOR)) }
            letters >= ENOUGH && proof >= if (letters * 2 > all) PROOF else PROOF_ASIDE
        }.keys.filterNotNull().toSet()
    }

    private fun weight(b: Block) = sqrt(b.letters.toDouble())

    fun of(blocks: List<Block>, page: String, target: String, known: Set<String>, likely: Set<String> = emptySet()): Result {
        val home = Script.forLanguage(page)
        // Labels in another script are read together too: one Cyrillic word may be any of six languages.
        val byScript = HashMap<Script, String>()
        fun together(s: Script) = byScript.getOrPut(s) { page(blocks.filter { it.script == s }, known.filterTo(HashSet()) { WrittenLanguages.possible(it, s) }, likely) ?: page }
        val own = blocks.map { b -> if (b.script != null && b.script != home && (b.own == null || b.letters < SENTENCE)) together(b.script) else b.own }
        val base = TranslationLanguages.assign(blocks.map { it.letters }, own, page,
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

    // Chosen on 912 screens cut from 40 web pages in 22 languages, and on 1200 single sentences.
    private const val LIKELY = 20.0
    private const val ENOUGH = 20
    private const val PROOF = 25.0
    private const val PROOF_ASIDE = 40.0
}
