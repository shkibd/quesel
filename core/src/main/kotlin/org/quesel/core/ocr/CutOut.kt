package org.quesel.core.ocr

import kotlin.math.ceil

/**
 * Region [r] of [src] with everything outside [loop] painted white: an object without its
 * background. [loop] is a closed line of [src] pixels (interleaved x, y); a pixel belongs to the
 * object when its centre is inside. White, because the upload format has no transparency. Without
 * a loop the region stays as it is.
 */
fun cutOut(src: ArgbImage, r: Region, loop: FloatArray?): ArgbImage {
    require(r.left >= 0 && r.top >= 0 && r.left + r.width <= src.width && r.top + r.height <= src.height) { "region outside the image" }
    val out = IntArray(r.width * r.height) { WHITE }
    if (loop == null) {
        for (row in 0 until r.height) System.arraycopy(src.pixels, (r.top + row) * src.width + r.left, out, row * r.width, r.width)
        return ArgbImage(r.width, r.height, out)
    }
    val crossings = FloatArray(loop.size / 2)
    for (row in 0 until r.height) {
        val y = r.top + row + 0.5f
        var n = 0
        var x0 = loop[loop.size - 2]
        var y0 = loop[loop.size - 1]
        for (i in loop.indices step 2) {
            val x1 = loop[i]
            val y1 = loop[i + 1]
            // Half-open, so a corner exactly on this row counts once.
            if ((y0 <= y) != (y1 <= y)) crossings[n++] = x0 + (y - y0) / (y1 - y0) * (x1 - x0)
            x0 = x1
            y0 = y1
        }
        crossings.sort(0, n)
        for (k in 0 until n - 1 step 2) {
            val from = ceil(crossings[k] - 0.5f).toInt().coerceIn(r.left, r.left + r.width)
            val to = ceil(crossings[k + 1] - 0.5f).toInt().coerceIn(from, r.left + r.width)
            System.arraycopy(src.pixels, (r.top + row) * src.width + from, out, row * r.width + from - r.left, to - from)
        }
    }
    return ArgbImage(r.width, r.height, out)
}

private const val WHITE = 0xFFFFFFFF.toInt()
