package org.quesel.net

import android.os.SystemClock
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.TextLine

/**
 * The image-space lines of the last Cloud Vision answer, matched by the identity of the string
 * [Net.cached] returned. Net owns the answer's lifetime (its cache time and clears); this only
 * remembers the parse, so another crop of the same image transforms the lines instead of
 * decoding and parsing the answer again. [put] keeps nothing while caching is off.
 *
 * The parse holds the screen text, so it must not outlive the answer it came from: it expires
 * after the same "Keep results in memory" time as Net's entry, and a sweep drops it then even
 * when no other search comes.
 */
internal class CloudOcrCache {
    private var json: String? = null
    private var lines: List<TextLine> = emptyList()
    /** When [lines] were stored, on the [SystemClock.elapsedRealtime] clock. */
    private var storedAt = 0L
    private var sweepPending = false
    private val sweep = Runnable { App.bg.execute(::expire) }
    /** Counts clears: lines parsed from an answer fetched before a clear are not stored after it. */
    private var generation = 0

    /** The current generation, taken before the answer is fetched and passed back to [put]. */
    @Synchronized fun generation() = generation

    @Synchronized
    fun get(json: String): List<TextLine>? {
        if (Prefs.cacheMinutes <= 0) {
            clear() // the screen text goes now, not when the next answer replaces it
            return null
        }
        if (this.json != null && age() >= Prefs.cacheMinutes * 60_000L) clear()
        return if (json === this.json) lines else null
    }

    @Synchronized
    fun put(json: String, lines: List<TextLine>, generation: Int) {
        if (generation != this.generation) return // cleared while this answer was fetched or parsed
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return
        }
        this.json = json
        this.lines = lines
        storedAt = SystemClock.elapsedRealtime()
        if (!sweepPending) {
            sweepPending = true
            App.main.postDelayed(sweep, Prefs.cacheMinutes * 60_000L + 1_000L)
        }
    }

    /** Drops the parse once it is older than the cache time; re-arms the sweep while one is kept. */
    @Synchronized
    private fun expire() {
        sweepPending = false
        if (json == null) return
        val ttl = Prefs.cacheMinutes * 60_000L
        val age = age()
        if (ttl <= 0 || age >= ttl) clear()
        else {
            sweepPending = true
            App.main.postDelayed(sweep, ttl - age + 1_000L)
        }
    }

    private fun age() = SystemClock.elapsedRealtime() - storedAt

    @Synchronized
    fun clear() {
        generation++
        json = null
        lines = emptyList()
    }
}
