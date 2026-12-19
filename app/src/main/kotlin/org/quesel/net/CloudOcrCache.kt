package org.quesel.net

import android.os.SystemClock
import org.quesel.ExpirySweep
import org.quesel.Prefs
import org.quesel.core.net.CloudOcrParsedCache
import org.quesel.core.ocr.TextLine

/**
 * The image-space lines of the last Cloud Vision answer, matched by the identity of the string
 * [Net.cached] returned. Net owns the answer's lifetime (its cache time and clears); this only
 * remembers the parse, so another crop of the same image transforms the lines instead of
 * decoding and parsing the answer again. [putPending] keeps nothing while caching is off.
 *
 * The parse holds the screen text, so it ends with the answer it came from: when Net's entry
 * expires, is evicted or is replaced, the parse goes too, at the next read or by a sweep at the
 * entry's actual deadline ([AnswerCache.deadline]) even when no other search comes.
 */
internal class CloudOcrCache {
    private val sweep = ExpirySweep(::dropExpired)
    private val slot = CloudOcrParsedCache(
        now = SystemClock::elapsedRealtime,
        rawDeadline = { key, json -> AnswerCache.deadline(key, json) },
        arm = { at -> sweep.arm(at) },
    )

    /** The current generation, taken before the answer is fetched and passed back to [putPending]. */
    fun generation() = slot.generation()

    fun get(key: String, json: String): List<TextLine>? {
        if (Prefs.cacheMinutes <= 0) {
            clear() // the screen text goes now, not when the next answer replaces it
            return null
        }
        return slot.get(key, json)
    }

    fun putPending(key: String, json: String, lines: List<TextLine>, generation: Int) {
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return
        }
        slot.putPending(key, json, lines, generation)
    }

    /** The raw answer is committed: schedule the sweep at its actual deadline. */
    fun commit(key: String, json: String) {
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return
        }
        slot.commit(key, json)
    }

    /** Reparses an answer that already lives in Net's cache, arming from its actual deadline. */
    fun putReparsed(key: String, json: String, lines: List<TextLine>, generation: Int) {
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return
        }
        slot.putReparsed(key, json, lines, generation)
    }

    /** Runs the sweep now: after the cache time was shortened. */
    fun sweepNow() = sweep.now()

    fun clear() = slot.clear()

    private fun dropExpired(): Long? {
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return null
        }
        return slot.dropExpired()
    }
}
