package org.quesel.core.net

import java.util.concurrent.CancellationException

/**
 * One translation run over the engine chain, publishing each block as soon as its engine answers
 * it (a screen fills in block by block) and taking back what a failed attempt published. Without
 * that, a cloud group that arrived before a later group failed stayed on screen when the fallback
 * ran and skipped that block, and a run whose engines all failed still showed partial cloud text
 * (review 6 item 2).
 */
object TranslationAttempt {
    /**
     * The first successful result of [attempt], like [TranslationFallback.first]. The second
     * argument of [attempt] reports a block's answer, which goes to [each] at once. When an attempt
     * that reported anything fails, [retract] runs before the next engine (or before the failure is
     * thrown): the caller clears every block it showed. A cancelled attempt is superseded work:
     * the caller drops its whole run, so nothing is retracted.
     */
    fun <E, T> first(chain: List<E>, cancelled: () -> Boolean, each: ((Int, String) -> Unit)?, retract: (() -> Unit)?,
                     attempt: (engine: E, report: (Int, String) -> Unit) -> T): T =
        TranslationFallback.first(chain, cancelled) { engine ->
            var reported = false
            try {
                attempt(engine) { index, text -> reported = true; each?.invoke(index, text) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (reported) retract?.invoke()
                throw e
            }
        }
}
