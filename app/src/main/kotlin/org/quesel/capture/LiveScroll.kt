package org.quesel.capture

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import org.quesel.core.live.Luma
import org.quesel.core.live.ScreenChange
import org.quesel.runSafely
import kotlin.math.abs
import kotlin.math.hypot

/**
 * What the app says about its scrolling, so live translation knows where the content is between
 * two shots: since the last frame, that of [area] (on the screen) went on by ([x], [y]). Main
 * thread only; times are those of [android.os.SystemClock.uptimeMillis].
 */
internal class LiveScroll {
    var area: Rect? = null
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    /** The app scrolled without saying how far. */
    var lost = false
        private set
    /** The last report was of a movement too fast to read along, or of one nobody can follow. */
    var fast = false
        private set
    /** Also read by the reader, off the main thread. */
    @Volatile var lastAt = 0L
        private set

    private val places = HashMap<Int, Pair<Int, Int>>()
    private var source = 0
    /** What the last frame already showed of a movement that had not been reported by then. */
    private var earlyX = 0f; private var earlyY = 0f; private var earlyAt = 0L

    /** False when nothing moved. */
    fun add(e: AccessibilityEvent): Boolean {
        val node = runSafely { e.source }.getOrNull() ?: return false // gone already
        val key = node.hashCode()
        val new = e.eventTime - lastAt > SAME_MS
        // Asking for the bounds each time costs a call to the app; they do not change while it scrolls.
        val at = area?.takeIf { key == source && !new } ?: Rect().also(node::getBoundsInScreen)
        @Suppress("DEPRECATION") if (Build.VERSION.SDK_INT < 33) runSafely { node.recycle() } // recycled already: harmless
        val before = places.put(key, e.scrollX to e.scrollY)
        var dx = e.scrollDeltaX; var dy = e.scrollDeltaY
        var known = true
        if (dx == UNKNOWN && dy == UNKNOWN || dx == 0 && dy == 0) {
            known = before != null && (e.scrollX > 0 || e.scrollY > 0 || before.first > 0 || before.second > 0)
            dx = if (before == null) 0 else e.scrollX - before.first; dy = if (before == null) 0 else e.scrollY - before.second
            // A layout, not a scroll.
            if (known && dx == 0 && dy == 0) return false
        }
        // Two places that scroll at once: the next frame tells.
        if (key != source && (x != 0f || y != 0f)) lost = true
        source = key; area = at
        if (new && e.eventTime - earlyAt < EARLY_MS) { x -= earlyX; y -= earlyY }
        earlyAt = 0L
        if (known) { x -= dx; y -= dy } else lost = true
        fast = !known || abs(dy) > at.height() * FAST || abs(dx) > at.width() * FAST
        lastAt = e.eventTime
        return true
    }

    /** [frame] shows the screen as it was at its time; what its [change] says has moved is accounted for. */
    fun seen(frame: LiveFrame, change: ScreenChange) {
        val px = Luma.SCALE * frame.bounds.width().toFloat() / frame.img.width
        val m = change.motions.filter { !it.still && abs(it.scale - 1) < 0.02f }.minByOrNull { hypot(it.dx * px - x, it.dy * px - y) }
        earlyAt = 0L
        if (frame.at > lastAt + SETTLE_MS) {
            x = 0f; y = 0f; lost = false
            if (m != null) { earlyX = m.dx * px; earlyY = m.dy * px; earlyAt = frame.at }
        } else if (m != null) { x -= m.dx * px; y -= m.dy * px }
        // Nothing could be followed: it went further than a screen, and all of it is new.
        else if (change.share > ELSEWHERE) { x = 0f; y = 0f }
    }

    fun clear() { x = 0f; y = 0f; lost = false; fast = false; area = null; places.clear(); earlyAt = 0L }

    companion object {
        /** Without another report for this long the scroll is over. */
        const val SETTLE_MS = 180L
        private const val UNKNOWN = -1
        /** A share of the area's size, between two reports about 100 ms apart. */
        private const val FAST = 0.012f
        private const val SAME_MS = 400L
        private const val EARLY_MS = 250L
        private const val ELSEWHERE = 0.35f
    }
}
