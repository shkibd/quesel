package org.quesel.core.geom

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** Axis-aligned box in image pixels (left, top, right, bottom). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val area get() = (width.coerceAtLeast(0f) * height.coerceAtLeast(0f))
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float, pad: Float = 0f) =
        x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad

    /**
     * The box moved inside a [width] x [height] image and never inverted: a box fully outside an
     * edge becomes a one-pixel sliver along that edge (a clamp that takes the lower bound from
     * the unclamped box throws here when the original edge lies outside the image).
     */
    fun clamp(width: Int, height: Int): Box {
        val l = left.coerceIn(0f, width - 1f)
        val t = top.coerceIn(0f, height - 1f)
        return Box(
            l,
            t,
            right.coerceIn(l + 1f, width.toFloat()),
            bottom.coerceIn(t + 1f, height.toFloat()),
        )
    }

    fun iou(o: Box): Float {
        val w = minOf(right, o.right) - maxOf(left, o.left)
        val h = minOf(bottom, o.bottom) - maxOf(top, o.top)
        if (w <= 0f || h <= 0f) return 0f
        val i = w * h
        return i / (area + o.area - i).coerceAtLeast(1e-6f)
    }

    fun toFloatArray() = floatArrayOf(left, top, right, bottom)
}

/** Quadrilateral in source-image pixel coordinates, points clockwise from top-left. */
class Quad(val xs: FloatArray, val ys: FloatArray) {
    init {
        require(xs.size == 4 && ys.size == 4) { "a quad must have four points" }
    }

    /** Axis-aligned bounds as left, top, right, bottom. */
    fun bounds(): FloatArray = withBounds { l, t, r, b -> floatArrayOf(l, t, r, b) }

    /** A block can accumulate bounds without allocating an array per line. */
    internal inline fun <T> withBounds(use: (Float, Float, Float, Float) -> T): T {
        var left = xs[0]
        var right = xs[0]
        var top = ys[0]
        var bottom = ys[0]
        for (i in 1 until 4) {
            if (xs[i] < left) left = xs[i]
            if (xs[i] > right) right = xs[i]
            if (ys[i] < top) top = ys[i]
            if (ys[i] > bottom) bottom = ys[i]
        }
        return use(left, top, right, bottom)
    }

    /** Direction of the top edge in radians; positive turns clockwise on screen (y grows down). */
    fun angle(): Float = atan2(ys[1] - ys[0], xs[1] - xs[0])

    /** Text height: the mean length of the left and right edges (the bounds overstate it when slanted). */
    fun height(): Float = (hypot(xs[3] - xs[0], ys[3] - ys[0]) + hypot(xs[2] - xs[1], ys[2] - ys[1])) / 2

    /**
     * The turned rectangle this text sits in, or null for upright text, whose bounds fit it already.
     * What counts is how far the line climbs over its length, measured against its height: half a
     * degree shows on a long line, while on a short word it is only the detector's rounding.
     */
    fun turned(): TurnedBox? {
        val dx = xs[1] - xs[0] + xs[2] - xs[3]
        val dy = ys[1] - ys[0] + ys[2] - ys[3]
        val h = height()
        if (dx > 0f && abs(dy) / 2 <= VISIBLE_CLIMB * h) return null
        if (dx == 0f && dy == 0f) return null
        return TurnedBox(xs.sum() / 4, ys.sum() / 4, hypot(dx, dy) / 2, h, atan2(dy, dx))
    }

    /** Bounds (left, top, right, bottom) in a frame turned by [theta]: the points rotated by -[theta]. */
    fun boundsIn(theta: Float): FloatArray {
        if (theta == 0f) return bounds()
        val c = cos(theta); val s = sin(theta)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until 4) {
            val x = xs[i] * c + ys[i] * s; val y = -xs[i] * s + ys[i] * c
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        return floatArrayOf(l, t, r, b)
    }

    private companion object {
        /** A line that climbs less than this share of its height looks upright. */
        const val VISIBLE_CLIMB = 0.2f
    }
}

/**
 * A rectangle turned by [angle] radians about its centre ([cx], [cy]), in image pixels: where a
 * slanted block of text sits.
 */
class TurnedBox(val cx: Float, val cy: Float, val width: Float, val height: Float, val angle: Float) {
    private val cos = cos(angle)
    private val sin = sin(angle)

    /** How far ([x], [y]) lies before or behind the box in the direction of its text; 0 beside it. */
    fun gapAlong(x: Float, y: Float): Float = max(0f, abs((x - cx) * cos + (y - cy) * sin) - width / 2)

    /** How far ([x], [y]) lies above or below the box, seen upright; 0 on its line. */
    fun gapAcross(x: Float, y: Float): Float = max(0f, abs((y - cy) * cos - (x - cx) * sin) - height / 2)

    /** The corners clockwise from the top-left as x, y pairs, seen upright. */
    fun corners(out: FloatArray = FloatArray(8)): FloatArray {
        for (i in 0 until 4) {
            val dx = if (i == 0 || i == 3) -width / 2 else width / 2
            val dy = if (i < 2) -height / 2 else height / 2
            out[2 * i] = cx + dx * cos - dy * sin
            out[2 * i + 1] = cy + dx * sin + dy * cos
        }
        return out
    }

    /** The upright box around it. */
    fun bounds(): Box {
        val w = (abs(width * cos) + abs(height * sin)) / 2
        val h = (abs(width * sin) + abs(height * cos)) / 2
        return Box(cx - w, cy - h, cx + w, cy + h)
    }

    /** The piece between two fractions of its width: a word of a line. */
    fun part(from: Float, to: Float): TurnedBox {
        val along = ((from + to) / 2 - 0.5f) * width
        return TurnedBox(cx + along * cos, cy + along * sin, (to - from) * width, height, angle)
    }
}

/** A rectangle of a source image, in its pixels. */
class Region(val left: Int, val top: Int, val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) { "region dimensions must be positive" } }
}
