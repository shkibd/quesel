package org.quesel.core.net

import java.util.concurrent.CancellationException

/**
 * The fallback over the configured translation engines. A superseded job must not reach another
 * provider, so [cancelled] is checked before the first engine and before every next one; an
 * engine that reports its own cancellation ends the chain instead of being treated as failed.
 */
object TranslationFallback {
    /**
     * The first successful result of [attempt], or the last engine failure when every engine
     * fails. Throws [CancellationException] as soon as [cancelled] turns true.
     */
    fun <E, T> first(chain: List<E>, cancelled: () -> Boolean, attempt: (E) -> T): T {
        var last: Exception? = null
        for (engine in chain) {
            if (cancelled()) throw CancellationException("translation cancelled")
            try {
                return attempt(engine)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IllegalStateException("no translation engine")
    }
}
