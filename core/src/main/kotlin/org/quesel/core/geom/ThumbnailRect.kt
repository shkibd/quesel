package org.quesel.core.geom

import org.quesel.core.ocr.PixelRect
import kotlin.math.ceil
import kotlin.math.floor

/**
 * [left], [top], [right], [bottom] (frame pixels, possibly fractional) as a whole-pixel rectangle
 * clipped to a [width] x [height] frame: the region a history thumbnail of just that detection
 * should keep. Null when the rectangle is empty, inverted or misses the frame entirely; a
 * thumbnail of nothing is worse than none.
 */
fun thumbnailRect(left: Float, top: Float, right: Float, bottom: Float, width: Int, height: Int): PixelRect? {
    if (width <= 0 || height <= 0) return null
    val l = maxOf(0, floor(left).toInt())
    val t = maxOf(0, floor(top).toInt())
    val r = minOf(width, ceil(right).toInt())
    val b = minOf(height, ceil(bottom).toInt())
    if (r <= l || b <= t) return null
    return PixelRect(l, t, r, b)
}
