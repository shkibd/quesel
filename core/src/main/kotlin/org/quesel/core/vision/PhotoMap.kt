package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage

/**
 * Where a screen shows pictures and where it is plain interface, on a coarse grid. Neighbouring
 * pixels of a photo almost always differ a little; backgrounds, cards and margins are exactly one
 * colour. Asking the outline network about plain areas is what produced outlines around nothing.
 */
class PhotoMap private constructor(val width: Int, val height: Int, private val busy: FloatArray) {
    private val sums = Integral(width, height) { busy[it] }
    /** Cells in a picture, with gaps closed (a plain sky inside a photo belongs to it). */
    private val picture: Integral
    private val border: BooleanArray
    private val raw = Integral(width, height) { i ->
        if (sums.mean(i % width - 2, i / width - 2, i % width + 3, i / width + 3) > BUSY) 1f else 0f
    }
    private val parts by lazy { PhotoParts(width, height, { picture.isSet(it) }, { raw.isSet(it) }) }

    init {
        val grown = Integral(width, height) { i -> if (raw.sum(i % width - 4, i / width - 4, i % width + 5, i / width + 5) > 0f) 1f else 0f }
        picture = Integral(width, height) { i -> if (grown.mean(i % width - 4, i / width - 4, i % width + 5, i / width + 5) > FULL) 1f else 0f }
        // Off the screen counts as outside: a mask cut by the screen edge is cropped there too.
        border = BooleanArray(width * height) { i ->
            val x = i % width; val y = i / width
            picture.sum(x - RIM, y - RIM, x + RIM + 1, y + RIM + 1) < (2 * RIM + 1) * (2 * RIM + 1) - 0.5f
        }
    }

    /** Whether the area around cell ([x], [y]) looks like part of a picture. */
    fun pictureAt(x: Int, y: Int): Boolean = sums.mean(x - WINDOW, y - WINDOW, x + WINDOW, y + WINDOW) >= BUSY

    /** Whether cell ([x], [y]) belongs to a picture, its plain parts included. */
    fun inPicture(x: Int, y: Int): Boolean = picture.isSet(y * width + x)

    /** Share of [mask]'s pixels that differ from their neighbour. */
    fun busyShare(mask: ObjectMask): Float {
        var s = 0f
        mask.forEach { x, y -> s += busy[y * width + x] }
        return s / mask.area
    }

    /** Share of [mask]'s edge that is only the picture's own border or the screen's: backgrounds have a lot of it. */
    fun rimShare(mask: ObjectMask): Float {
        var edge = 0
        var rim = 0
        mask.forEachEdge { x, y -> edge++; if (border[y * width + x]) rim++ }
        return if (edge == 0) 0f else rim.toFloat() / edge
    }

    /** Whether [mask] is the wall, sky or ground of its picture rather than something in it; [solid] is its share of the hull around it. */
    fun isBackdrop(mask: ObjectMask, solid: Float): Boolean = parts.isBackdrop(mask, solid)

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

        fun isSet(i: Int): Boolean = sum(i % w, i / w, i % w + 1, i / w + 1) > 0.5f

        fun mean(l: Int, t: Int, r: Int, b: Int): Float {
            val n = (r.coerceIn(0, w) - l.coerceIn(0, w)) * (b.coerceIn(0, h) - t.coerceIn(0, h))
            return if (n <= 0) 0f else sum(l, t, r, b) / n
        }
    }

    companion object {
        /** An area is a picture when this share of its pixels differ from the next one. */
        const val BUSY = 0.3f
        private const val FULL = 0.999f
        private const val WINDOW = 7
        private const val RIM = 3

        fun of(img: ArgbImage, width: Int = EdgeTam.GRID_W, height: Int = EdgeTam.GRID_H): PhotoMap {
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
