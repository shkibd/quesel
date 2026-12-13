package org.quesel.core.net

/**
 * Which languages the blocks of a screen are in, from what the on-device classifier read for
 * each block. Kept here so the rule for short blocks is testable with the real CLD3 answers.
 *
 * A block under [SHORT_LETTERS] letters is usually a button or a label, and one or two words give
 * the classifier almost nothing: within one script its answer is close to random ("Settings" is
 * Malay at 0.90, "Edit" Ukrainian at 0.98, "Guten Morgen" Dutch), and no threshold separates a
 * real foreign phrase from an English button (review 7 #3). So a short block follows the page,
 * unless it is written in another script than the page: "Настройки" or "設定" on an English page
 * is foreign whatever word it is, and keeps its own answer. A short block never votes for the
 * page's language either: what the page is written in comes from its sentences.
 */
object TranslationLanguages {
    /** Blocks with fewer letters than this are short: one or two words. */
    const val SHORT_LETTERS = 12

    /** A short block's own answer counts only from this probability; below it the page wins. */
    const val SHORT_CONFIDENCE = 0.3f

    /** The long-block probability floor; CLD3's reliable flag is the real guard on top of it. */
    const val LONG_CONFIDENCE = 0.3f

    /** The classifier's first answer for one block: its language and how sure it is. */
    data class Answer(val language: String, val probability: Float, val reliable: Boolean)

    /**
     * The block's own language, or null when the classifier is not sure enough: a long block
     * needs CLD3's reliable flag, a short block only [SHORT_CONFIDENCE]. Null means the block
     * takes the page's language, which is what happened to every short label before.
     */
    fun own(letters: Int, answer: Answer?): String? {
        if (answer == null) return null
        return if (letters < SHORT_LETTERS) {
            if (answer.probability >= SHORT_CONFIDENCE) answer.language else null
        } else {
            if (answer.reliable && answer.probability >= LONG_CONFIDENCE) answer.language else null
        }
    }

    /**
     * The page's language: the commonest own language of its long blocks other than [target], or
     * null when no long block has one (the caller then reads all the text together). A short
     * label before the first sentence must not decide the page.
     */
    fun main(letters: List<Int>, own: List<String?>, target: String): String? =
        own.indices
            .filter { letters[it] >= SHORT_LETTERS && own[it] != null && own[it] != target }
            .groupingBy { own[it] }.eachCount().maxByOrNull { it.value }?.key

    /**
     * The language of each block. A block without an own answer takes the page's [main]; so does a
     * short one ([letters] under [SHORT_LETTERS]) unless [otherScript] says it is written in another
     * script than the page. A different own answer of a long block still takes [main] when the
     * page's language is a [plausible] reading of it (a line of Polish read as Czech, or as the
     * target language and then left untranslated, goes with the page).
     */
    fun assign(
        letters: List<Int>, own: List<String?>, main: String?,
        plausible: (Int) -> Boolean, otherScript: (Int) -> Boolean,
    ): List<String?> =
        own.indices.map { index ->
            val language = own[index]
            when {
                language == null -> main
                letters[index] < SHORT_LETTERS && !otherScript(index) -> main
                main != null && language != main && plausible(index) -> main
                else -> language
            }
        }
}
