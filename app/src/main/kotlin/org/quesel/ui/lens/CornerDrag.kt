package org.quesel.ui.lens

import android.graphics.RectF
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Resizing a selection by one of its corners, in frame pixels. A corner that is only touched
 * stays where it is; a cancelled drag puts the rectangle back.
 */
internal class CornerDrag {
    private var corner = -1
    private var x0 = 0f
    private var y0 = 0f
    private val from = RectF()

    /** A corner is held. */
    val held: Boolean get() = corner >= 0
    /** The held corner has left the place it was touched. */
    var moved = false
        private set

    /** Holds the corner of [r] nearest to ([x], [y]) within [reach]; false when none is that near. */
    fun grab(r: RectF, x: Float, y: Float, reach: Float): Boolean {
        release()
        var best = reach
        for (i in 0 until 4) {
            val dist = hypot(x - (if (i == 0 || i == 3) r.left else r.right), y - (if (i < 2) r.top else r.bottom))
            if (dist < best) { best = dist; corner = i }
        }
        if (!held) return false
        x0 = x; y0 = y; from.set(r)
        return true
    }

    /**
     * Moves the held corner of [r] to ([x], [y]), keeping both sides at least [minSide]; false
     * while the finger is still within [slop] of where it went down.
     */
    fun drag(r: RectF, x: Float, y: Float, slop: Float, minSide: Float): Boolean {
        if (!moved && hypot(x - x0, y - y0) <= slop) return false
        moved = true
        if (corner == 0 || corner == 3) r.left = min(x, r.right - minSide) else r.right = max(x, r.left + minSide)
        if (corner < 2) r.top = min(y, r.bottom - minSide) else r.bottom = max(y, r.top + minSide)
        return true
    }

    /** Puts [r] back as it was when the corner was held. */
    fun restore(r: RectF) { if (held && moved) r.set(from) }

    fun release() { corner = -1; moved = false }
}
