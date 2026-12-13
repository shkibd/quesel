package org.quesel.net

import android.os.SystemClock
import org.quesel.ExpirySweep
import org.quesel.Prefs
import org.quesel.core.ocr.TextLine

/**
 * The image-space lines of the last Cloud Vision answer, matched by the identity of the string
 * [Net.cached] returned. Net owns the answer's lifetime (its cache time and clears); this only
 * remembers the parse, so another crop of the same image transforms the lines instead of
 * decoding and parsing the answer again. [put] keeps nothing while caching is off.
 *
 * The parse holds the screen text, so it ends with the answer it came from: when Net's entry
 * expires, is evicted or is replaced, the parse goes too, at the next read or by a sweep at the
 * entry's deadline ([AnswerCache.deadline]) even when no other search comes.
 */
internal class CloudOcrCache {
    /** One stored parse: the answer string Net cached under [key], and its lines. */
    private class Parse(val key: String, val json: String, val lines: List<TextLine>)

    private var parse: Parse? = null
    /** Counts clears: lines parsed from an answer fetched before a clear are not stored after it. */
    private var generation = 0
    private val sweep = ExpirySweep(::dropExpired)

    /** The current generation, taken before the answer is fetched and passed back to [put]. */
    @Synchronized fun generation() = generation

    fun get(key: String, json: String): List<TextLine>? {
        if (Prefs.cacheMinutes <= 0) {
            clear() // the screen text goes now, not when the next answer replaces it
            return null
        }
        val p = synchronized(this) { parse }?.takeIf { it.json === json && it.key == key } ?: return null
        // Net's lock is taken outside this one: no lock is held while another object's is taken.
        if (deadline(p) == null) {
            drop(p)
            return null
        }
        return p.lines
    }

    fun put(key: String, json: String, lines: List<TextLine>, generation: Int) {
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return
        }
        synchronized(this) {
            if (generation != this.generation) return // cleared while this answer was fetched or parsed
            parse = Parse(key, json, lines)
        }
        // Net stores the answer right after its computation returns, so it expires about one
        // cache time from now; the sweep moves on to Net's exact deadline if it is later.
        sweep.arm(SystemClock.elapsedRealtime() + Prefs.cacheMinutes * 60_000L)
    }

    /** Runs the sweep now: after the cache time was shortened. */
    fun sweepNow() = sweep.now()

    /** When [p]'s answer leaves Net's cache, or null when it is already gone. */
    private fun deadline(p: Parse): Long? =
        AnswerCache.deadline(p.key, p.json)?.takeIf { it > SystemClock.elapsedRealtime() }

    private fun dropExpired(): Long? {
        val p = synchronized(this) { parse } ?: return null
        return deadline(p) ?: run { drop(p); null }
    }

    /** Drops [p] unless a newer parse has replaced it meanwhile. */
    @Synchronized private fun drop(p: Parse) {
        if (parse === p) parse = null
    }

    @Synchronized
    fun clear() {
        generation++
        parse = null
    }
}
