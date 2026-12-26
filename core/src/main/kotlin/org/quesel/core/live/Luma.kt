package org.quesel.core.live

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

/** The brightness of a screen at half the size it is read at: enough to follow where its content went. */
class Luma(val width: Int, val height: Int, val px: ByteArray) {
    init { require(px.size == width * height) { "one byte for each pixel" } }

    fun at(x: Int, y: Int): Int = px[y * width + x].toInt() and 0xff

    /** Between the pixels, or -1 outside. */
    fun at(x: Float, y: Float): Float {
        if (x < 0f || y < 0f || x > width - 1f || y > height - 1f) return -1f
        val x0 = x.toInt(); val y0 = y.toInt()
        val x1 = if (x0 + 1 < width) x0 + 1 else x0; val y1 = if (y0 + 1 < height) y0 + 1 else y0
        val fx = x - x0; val fy = y - y0
        val top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * fx
        val bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * fx
        return top + (bottom - top) * fy
    }

    companion object {
        const val SCALE = 2

        /** Each pixel is the mean of [SCALE] by [SCALE] pixels of [img]. */
        fun of(img: ArgbImage): Luma {
            val w = img.width / SCALE; val h = img.height / SCALE
            require(w > 0 && h > 0) { "the image is too small" }
            val out = ByteArray(w * h)
            val row = IntArray(w)
            for (y in 0 until h) {
                row.fill(0)
                for (k in 0 until SCALE) {
                    var i = (y * SCALE + k) * img.width
                    for (x in 0 until w) for (j in 0 until SCALE) {
                        val p = img.pixels[i++]
                        row[x] += ((p shr 16) and 0xff) * 77 + ((p shr 8) and 0xff) * 150 + (p and 0xff) * 29
                    }
                }
                for (x in 0 until w) out[y * w + x] = (row[x] / (256 * SCALE * SCALE)).toByte()
            }
            return Luma(w, h, out)
        }
    }
}

/** Where content went: a point (x, y) of the last frame is at (x * scale + dx, y * scale + dy) in this one. */
data class Motion(val scale: Float, val dx: Float, val dy: Float) {
    fun x(x: Float) = x * scale + dx
    fun y(y: Float) = y * scale + dy
    val still get() = this == STILL
    /** Less than a letter's width: a layout that settled, or a page that is measured a hair differently. */
    val little get() = scale in 0.99f..1.01f && kotlin.math.abs(dx) < 2f && kotlin.math.abs(dy) < 2f
    fun of(b: Box) = Box(x(b.left), y(b.top), x(b.right), y(b.bottom))
    /** This movement and then [next]. */
    fun then(next: Motion) = Motion(scale * next.scale, next.x(dx), next.y(dy))

    companion object { val STILL = Motion(1f, 0f, 0f) }
}
