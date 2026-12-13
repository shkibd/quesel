package org.quesel.core.net

/**
 * One translation run whose answers are held back until the engine attempt is known to have
 * succeeded. The overlay used to publish every block as soon as the engine answered it, so a
 * cloud group that arrived before a later group failed stayed on screen when the fallback ran
 * and skipped that block; a run whose engines all failed still showed the partial cloud text.
 *
 * Each attempt keeps its own answers. A failed attempt's answers are dropped with it, and the
 * successful attempt's whole set is the only one published, once, in the order it was answered.
 */
object TranslationAttempt {
    /**
     * The first successful result of [attempt], like [TranslationFallback.first]. The second
     * argument of [attempt] collects a block's answer; [each] sees the winning attempt's answers
     * only after that attempt returned, or no answer at all when every engine failed.
     */
    fun <E, T> first(chain: List<E>, cancelled: () -> Boolean, each: ((Int, String) -> Unit)?,
                     attempt: (engine: E, report: (Int, String) -> Unit) -> T): T =
        TranslationFallback.first(chain, cancelled) { engine ->
            val answers = ArrayList<Pair<Int, String>>()
            val result = attempt(engine) { index, text -> answers += index to text }
            if (each != null) answers.forEach { (index, text) -> each(index, text) }
            result
        }
}
