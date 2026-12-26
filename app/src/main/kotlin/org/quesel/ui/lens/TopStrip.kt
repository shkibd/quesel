package org.quesel.ui.lens

import android.view.MotionEvent
import org.quesel.core.ui.EdgePull

/**
 * The strip of the hidden status bar above the frozen screen. A finger there wants the status bar,
 * and other apps put their own triggers on it: an accessibility service whose window lies over the
 * strip keeps the touch and then repeats it for the app below, as a tap or a short swipe of its
 * own. Taken for a selection, those searched the top of the screen by themselves.
 */
internal class TopStrip {
    /** Height of the status bar. */
    var bar = 0
    /** Height from which a swipe down belongs to the system; not less than [bar]. */
    var pull = 0

    private var onBar = false
    private var fromEdge = false
    private var repeated = false
    private var downX = 0f; private var downY = 0f

    /** First look at every event; true when its gesture is not for the screen at all. */
    fun touch(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = e.x; downY = e.y
            onBar = e.y < bar
            // The hidden status bar still takes the touches on it; once the finger leaves it, the
            // touch arrives here as a new one, wherever it is by then, but keeps its older start.
            fromEdge = e.y < pull || e.eventTime > e.downTime
            // Elsewhere such touches are welcome: Switch Access and Voice Access work with them.
            repeated = onBar && e.flags and FROM_SERVICE != 0
        }
        return repeated
    }

    /** Whether the stroke so far, now at ([x], [y]) and [width] by [height] in all, pulls the status bar down. */
    fun isPull(x: Float, y: Float, width: Float, height: Float) = fromEdge && EdgePull.isPull(x - downX, y - downY, width, height)

    /** Whether a finished gesture was for the status bar: a tap on it, or a stroke that never left it for [bottom]. */
    fun keeps(tap: Boolean, bottom: Float) = onBar && (tap || bottom < pull)

    private companion object {
        /** MotionEvent.FLAG_IS_ACCESSIBILITY_EVENT, which the SDK hides: sent by an accessibility service (Android 12+). */
        const val FROM_SERVICE = 0x800
    }
}
