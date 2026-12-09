package org.quesel.core.ocr

/** Packed 0xAARRGGBB pixels, row-major (same layout as Android Bitmap.getPixels). */
class ArgbImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(pixels.size == width * height) { "pixels must contain width * height values" }
    }
}

/** Quadrilateral in source-image pixel coordinates, points clockwise from top-left. */
class Quad(val xs: FloatArray, val ys: FloatArray) {
    init {
        require(xs.size == 4 && ys.size == 4) { "a quad must have four points" }
    }

    /** Axis-aligned bounds as left, top, right, bottom. */
    fun bounds(): FloatArray {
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
        return floatArrayOf(left, top, right, bottom)
    }

    /** Direction of the top edge in radians; positive turns clockwise on screen (y grows down). */
    fun angle(): Float = kotlin.math.atan2(ys[1] - ys[0], xs[1] - xs[0])

    /** Text height: the mean length of the left and right edges (the bounds overstate it when slanted). */
    fun height(): Float =
        (kotlin.math.hypot(xs[3] - xs[0], ys[3] - ys[0]) + kotlin.math.hypot(xs[2] - xs[1], ys[2] - ys[1])) / 2

    /** Bounds (left, top, right, bottom) in a frame turned by [theta]: the points rotated by -[theta]. */
    fun boundsIn(theta: Float): FloatArray {
        if (theta == 0f) return bounds()
        val c = kotlin.math.cos(theta); val s = kotlin.math.sin(theta)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in 0 until 4) {
            val x = xs[i] * c + ys[i] * s; val y = -xs[i] * s + ys[i] * c
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        return floatArrayOf(l, t, r, b)
    }
}

/**
 * A rectangle turned by [angle] radians about its centre ([cx], [cy]), in image pixels: where a
 * slanted block of text sits.
 */
class TurnedBox(val cx: Float, val cy: Float, val width: Float, val height: Float, val angle: Float)

class TextLine(
    val text: String,
    val quad: Quad,
    val confidence: Float,
    /** Centre of each emitted character along the line, as a fraction of its length. */
    val charPos: FloatArray,
)

class TextBlock(val lines: List<TextLine>) {
    val text: String = lines.joinToString("\n") { it.text }

    fun bounds(): FloatArray {
        if (lines.isEmpty()) return floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f)
        val first = lines[0].quad.bounds()
        var left = first[0]
        var top = first[1]
        var right = first[2]
        var bottom = first[3]
        for (i in 1 until lines.size) {
            val b = lines[i].quad.bounds()
            if (b[0] < left) left = b[0]
            if (b[1] < top) top = b[1]
            if (b[2] > right) right = b[2]
            if (b[3] > bottom) bottom = b[3]
        }
        return floatArrayOf(left, top, right, bottom)
    }

    /**
     * The block as a turned rectangle: its median line angle, or upright when that is within
     * [UPRIGHT] of horizontal (then the same rectangle as [bounds]).
     */
    fun box(): TurnedBox {
        if (lines.isEmpty()) return TurnedBox(0f, 0f, 0f, 0f, 0f)
        val theta = frameAngle(lines)
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (line in lines) {
            val q = line.quad.boundsIn(theta)
            if (q[0] < l) l = q[0]; if (q[1] < t) t = q[1]; if (q[2] > r) r = q[2]; if (q[3] > b) b = q[3]
        }
        val mx = (l + r) / 2; val my = (t + b) / 2
        val c = kotlin.math.cos(theta); val s = kotlin.math.sin(theta)
        return TurnedBox(mx * c - my * s, mx * s + my * c, r - l, b - t, theta)
    }

    companion object {
        /** Lines within this many radians (about 3 degrees) of horizontal are treated as upright. */
        const val UPRIGHT = 0.05f

        /**
         * The frame [box] uses for [lines] and their readers use for row ordering: the median
         * line angle, or 0 when that is within [UPRIGHT]. Computed without materialising the
         * block's text or bounds.
         */
        internal fun frameAngle(lines: List<TextLine>): Float {
            if (lines.isEmpty()) return 0f
            val angles = FloatArray(lines.size) { lines[it].quad.angle() }
            angles.sort()
            val median = angles[angles.size / 2]
            return if (kotlin.math.abs(median) < UPRIGHT) 0f else median
        }
    }
}
