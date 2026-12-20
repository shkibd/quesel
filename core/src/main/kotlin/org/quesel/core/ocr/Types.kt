package org.quesel.core.ocr

/** Packed 0xAARRGGBB pixels, row-major (same layout as Android Bitmap.getPixels). */
class ArgbImage(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(pixels.size == width * height) { "pixels must contain width * height values" }
    }
}

/** [org.quesel.core.geom.Quad], kept at its historical package for callers. */
typealias Quad = org.quesel.core.geom.Quad

/** [org.quesel.core.geom.TurnedBox], kept at its historical package for callers. */
typealias TurnedBox = org.quesel.core.geom.TurnedBox

class TextLine(
    val text: String,
    val quad: Quad,
    val confidence: Float,
    /** Centre of each emitted character along the line, as a fraction of its length. */
    val charPos: FloatArray,
    /**
     * The paragraph the recognizer itself put this line in (Cloud Vision does), unique within one
     * read, or [NO_PARAGRAPH] when paragraphs are left to [TextLayout.groupBlocks]' geometry.
     */
    val paragraph: Int = NO_PARAGRAPH,
) {
    companion object {
        const val NO_PARAGRAPH = -1
    }
}

class TextBlock(val lines: List<TextLine>) {
    val text: String = lines.joinToString("\n") { it.text }

    fun bounds(): FloatArray {
        if (lines.isEmpty()) return floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f)
        val result = lines.first().quad.bounds()
        for (i in 1 until lines.size) {
            lines[i].quad.withBounds { l, t, r, b ->
                if (l < result[0]) result[0] = l
                if (t < result[1]) result[1] = t
                if (r > result[2]) result[2] = r
                if (b > result[3]) result[3] = b
            }
        }
        return result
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
