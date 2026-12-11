package org.quesel.net

import android.os.SystemClock
import org.quesel.Prefs
import org.quesel.core.ocr.TextLine

/**
 * The parsed lines of the last Cloud Vision answer, matched by the identity of the string
 * [Net.cached] returned and by the transform (the boxes are mapped while parsing). It follows
 * the same lifetime as Net's raw answer: entries expire with [Prefs.cacheMinutes], [put] keeps
 * nothing while caching is off, and [clear] drops them for the memory and lock handlers.
 */
internal class CloudOcrCache {
    private var json: String? = null
    private var at = 0L
    private var scale = 0f
    private var dx = 0f
    private var dy = 0f
    private var lines: List<TextLine> = emptyList()

    @Synchronized
    fun get(json: String, scale: Float, dx: Float, dy: Float): List<TextLine>? {
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return null
        }
        if (json !== this.json || scale != this.scale || dx != this.dx || dy != this.dy) return null
        if (SystemClock.elapsedRealtime() - at >= Prefs.cacheMinutes * 60_000L) return null
        return lines
    }

    @Synchronized
    fun put(json: String, scale: Float, dx: Float, dy: Float, lines: List<TextLine>) {
        if (Prefs.cacheMinutes <= 0) {
            clear()
            return
        }
        this.json = json
        this.scale = scale
        this.dx = dx
        this.dy = dy
        this.at = SystemClock.elapsedRealtime()
        this.lines = lines
    }

    @Synchronized
    fun clear() {
        json = null
        at = 0L
        lines = emptyList()
    }
}
