package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage

/**
 * Where a screen shows pictures and where it is plain interface, on a coarse grid. Neighbouring
 * pixels of a photo almost always differ a little; backgrounds, cards and margins are exactly one
 * colour.
 */
class PhotoMap private constructor(val width: Int, val height: Int, private val busy: FloatArray) {
    private val sums = Integral(width, height) { busy[it] }

    /** Whether there is any picture on the screen. */
    val any: Boolean = (0 until width * height).any { pictureAt(it % width, it / width) }

    /** Whether the area around a point looks like part of a picture; [x] and [y] are shares of the screen's sides. */
    fun pictureAt(x: Float, y: Float): Boolean = pictureAt((x * width).toInt(), (y * height).toInt())

    private fun pictureAt(x: Int, y: Int): Boolean = sums.mean(x - WINDOW, y - WINDOW, x + WINDOW + 1, y + WINDOW + 1) >= BUSY

    /** Share of [mask]'s pixels that differ from their neighbour. */
    fun busyShare(mask: ObjectMask): Float {
        var s = 0f
        mask.forEach { x, y -> s += busy[y * width + x] }
        return s / mask.area
    }

    /** Sums of any rectangle of the grid in constant time; rectangles are cut to the grid. */
    private class Integral(private val w: Int, private val h: Int, value: (Int) -> Float) {
        private val s = FloatArray((w + 1) * (h + 1))

        init {
            for (y in 0 until h) {
                var row = 0f
                for (x in 0 until w) {
                    row += value(y * w + x)
                    s[(y + 1) * (w + 1) + x + 1] = s[y * (w + 1) + x + 1] + row
                }
            }
        }

        fun sum(l: Int, t: Int, r: Int, b: Int): Float {
            val x0 = l.coerceIn(0, w); val x1 = r.coerceIn(0, w); val y0 = t.coerceIn(0, h); val y1 = b.coerceIn(0, h)
            return s[y1 * (w + 1) + x1] - s[y0 * (w + 1) + x1] - s[y1 * (w + 1) + x0] + s[y0 * (w + 1) + x0]
        }

        fun mean(l: Int, t: Int, r: Int, b: Int): Float {
            val n = (r.coerceIn(0, w) - l.coerceIn(0, w)) * (b.coerceIn(0, h) - t.coerceIn(0, h))
            return if (n <= 0) 0f else sum(l, t, r, b) / n
        }
    }

    companion object {
        /** An area is a picture when this share of its pixels differ from the next one. */
        const val BUSY = 0.3f
        /** Cells looked at to every side: some 20 dp. */
        private const val WINDOW = 4

        fun of(img: ArgbImage, width: Int = Yoloe.GRID_W, height: Int = Yoloe.GRID_H): PhotoMap {
            val differ = IntArray(width * height)
            val count = IntArray(width * height)
            val column = IntArray(img.width) { it * width / img.width }
            for (y in 0 until img.height) {
                val row = y * height / img.height * width
                val at = y * img.width
                for (x in 0 until img.width - 1) {
                    val cell = row + column[x]
                    count[cell]++
                    if (img.pixels[at + x] != img.pixels[at + x + 1]) differ[cell]++
                }
            }
            return PhotoMap(width, height, FloatArray(width * height) { if (count[it] == 0) 0f else differ[it].toFloat() / count[it] })
        }
    }
}
