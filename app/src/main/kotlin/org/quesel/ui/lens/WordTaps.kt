package org.quesel.ui.lens

import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import org.quesel.ui.LensView
import org.quesel.ui.dpF
import kotlin.math.hypot

/**
 * Words that can be selected in Select, where they are not highlighted: a tap takes one, holding
 * one and dragging takes more, and the handles change it. Every other gesture stays the lens's own:
 * a drag that starts on a word still circles.
 */
internal class WordTaps(private val view: LensView, private val text: TextSelection) {
    /** The gesture under way belongs to the words. */
    private var owns = false
    private var downX = 0f; private var downY = 0f
    private var pad = 0f
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val hold = Runnable {
        if (text.press(downX, downY, pad, HapticFeedbackConstants.LONG_PRESS)) { owns = true; view.wordsTaken() }
    }

    /** First look at every event; true when it is the words' and the lens leaves it alone. */
    fun touch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { cancel(); owns = text.onHandle(e.x, e.y) }
            MotionEvent.ACTION_MOVE -> if (!owns && hypot(e.x - downX, e.y - downY) > slop) view.removeCallbacks(hold)
            else -> view.removeCallbacks(hold)
        }
        return owns && text.touch(e)
    }

    /** The lens starts a gesture at ([x], [y]) that turns into a selection of words if the finger rests on one. */
    fun arm(x: Float, y: Float, frameScale: Float) {
        downX = x; downY = y
        pad = view.context.dpF(4f) / frameScale // a finger is less exact than the word boxes
        if (text.onWord(x, y, pad)) view.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
    }

    /** A tap at the place given to [arm]: true when it took a word. */
    fun tap(): Boolean {
        if (!text.press(downX, downY, pad, HapticFeedbackConstants.CONTEXT_CLICK)) return false
        view.wordsTaken()
        text.lift()
        return true
    }

    /** Another kind of selection starts: the selected words let go. */
    fun leave() {
        if (text.textSel == null) return
        text.clear(); text.onTextCleared()
    }

    fun cancel() { view.removeCallbacks(hold); owns = false }
}
