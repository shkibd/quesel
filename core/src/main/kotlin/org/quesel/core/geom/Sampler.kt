package org.quesel.core.geom

import kotlin.math.floor

/**
 * Half-pixel source coordinates for one axis of a bilinear resize: destination pixel [i] lies
 * between source pixels [low] and [high], [weight] of the way to [high]. Paddle's resizer and
 * both its crops use this convention, so it exists once for every sampler in the app.
 */
internal class Weights(srcSize: Int, dstSize: Int) {
    val low = IntArray(dstSize)
    val high = IntArray(dstSize)
    val weight = FloatArray(dstSize)

    init {
        val scale = srcSize.toDouble() / dstSize
        val max = srcSize - 1
        for (i in 0 until dstSize) {
            var value = (i + 0.5) * scale - 0.5
            if (value < 0.0) value = 0.0 else if (value > max) value = max.toDouble()
            val lo = floor(value).toInt()
            low[i] = lo
            high[i] = if (lo < max) lo + 1 else max
            weight[i] = (value - lo).toFloat()
        }
    }
}

/** Bilinear interpolation of one colour channel of four packed ARGB pixels. */
internal fun bilinear(p00: Int, p10: Int, p01: Int, p11: Int, shift: Int, fx: Float, fy: Float): Float {
    val c00 = (p00 ushr shift) and 0xFF
    val c10 = (p10 ushr shift) and 0xFF
    val c01 = (p01 ushr shift) and 0xFF
    val c11 = (p11 ushr shift) and 0xFF
    val top = c00 + (c10 - c00) * fx
    val bottom = c01 + (c11 - c01) * fx
    return top + (bottom - top) * fy
}
