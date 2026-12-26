package org.quesel.capture

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.quesel.runSafely

/**
 * What the app says about its scrolling. Android tells only about every tenth of a second, which
 * is enough to know what moves and when it rests, but not to follow it ([LiveAnchor] does that
 * where the app lets it). Main thread only; times are those of [android.os.SystemClock.uptimeMillis].
 */
internal class LiveScroll {
    /** The part of the screen that scrolled last. */
    var area: Rect? = null
        private set
    /** Also read by the reader, off the main thread. */
    @Volatile var lastAt = 0L
        private set

    private val places = HashMap<Int, Pair<Int, Int>>()
    private var source = 0

    /** False when nothing moved. [found] gets the place that scrolls when it is another one than before. */
    fun add(e: AccessibilityEvent, found: (AccessibilityNodeInfo) -> Unit): Boolean {
        val node = runSafely { e.source }.getOrNull() ?: return false // gone already
        val key = node.hashCode()
        val before = places.put(key, e.scrollX to e.scrollY)
        val told = e.scrollDeltaX.let { it != UNKNOWN && it != 0 } || e.scrollDeltaY.let { it != UNKNOWN && it != 0 }
        // The same place as before is a layout, not a scroll.
        val moved = told || before == null || before != e.scrollX to e.scrollY || (e.scrollX <= 0 && e.scrollY <= 0)
        if (moved) {
            // Asking for the bounds each time costs a call to the app; they do not change while it scrolls.
            if (area == null || key != source || e.eventTime - lastAt > SAME_MS) area = Rect().also(node::getBoundsInScreen)
            lastAt = e.eventTime
            if (key != source) { source = key; found(node); return true }
        }
        @Suppress("DEPRECATION") if (Build.VERSION.SDK_INT < 33) runSafely { node.recycle() } // recycled already: harmless
        return moved
    }

    fun clear() { area = null; source = 0; places.clear() }

    private companion object {
        const val UNKNOWN = -1
        const val SAME_MS = 400L
    }
}
