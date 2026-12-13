package org.quesel.net

import org.quesel.Prefs
import org.quesel.core.ocr.TextLine

/**
 * The image-space lines of the last Cloud Vision answer, matched by the identity of the string
 * [Net.cached] returned. Net owns the answer's lifetime (its cache time and clears); this only
 * remembers the parse, so another crop of the same image transforms the lines instead of
 * decoding and parsing the answer again. [put] keeps nothing while caching is off.
 */
internal class CloudOcrCache {
    private var json: String? = null
    private var lines: List<TextLine> = emptyList()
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
    }

    @Synchronized
    fun clear() {
        generation++
        json = null
        lines = emptyList()
    }
}
