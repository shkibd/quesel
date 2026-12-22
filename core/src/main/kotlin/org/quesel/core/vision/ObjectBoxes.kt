package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.geom.Weights
import org.quesel.core.geom.bilinear
import org.quesel.core.ocr.ArgbImage
import kotlin.math.min

/** One thing the detector saw, in frame pixels. */
class ObjectBox(val box: Box, val score: Float)

/**
 * Rough boxes around the everyday things on a whole screen: PP-PicoDet on the whole frame (keeps
 * large things whole) and on overlapping square tiles (finds small ones), merged. They are only
 * hints for [ScreenOutlines], which asks the outline network about each of them.
 */
object ObjectBoxes {
    /** One answer before merging; [cut] marks a box that a tile edge clipped. */
    class Proposal(val box: Box, val score: Float, val cut: Boolean = false)

    private class Tile(val left: Int, val top: Int, val width: Int, val height: Int)

    /** One look over [img]: its [jobs] can run in any order and side by side; when all have, [boxes] has the answer. */
    class Search(private val img: ArgbImage) {
        private val tiles = tiles(img.width, img.height)
        private val found = arrayOfNulls<List<Proposal>>(tiles.size)

        /** [run] takes a planar BGR tensor of [PicoDet.INPUT] squared and returns the network's outputs. */
        fun jobs(run: (FloatArray) -> List<Pair<FloatArray, IntArray>>): List<() -> Unit> =
            tiles.mapIndexed { i, t -> { found[i] = look(t, i > 0, run) } }

        fun boxes(): List<ObjectBox> = merge(found.flatMap { it.orEmpty() }, img.width, img.height)

        private fun look(t: Tile, part: Boolean, run: (FloatArray) -> List<Pair<FloatArray, IntArray>>): List<Proposal> {
            // Letterboxed, not squashed: the padding stays zero, the network's mean colour.
            val scale = maxOf(t.width, t.height).toFloat() / PicoDet.INPUT
            return PicoDet.decodeAll(run(tensor(img, t)), 0f, 0f, scale, scale, t.width, t.height).map { d ->
                val b = d.box
                val cut = part && ((t.left > 0 && b.left <= 1f) || (t.top > 0 && b.top <= 1f) ||
                    (t.left + t.width < img.width && b.right >= t.width - 1f) || (t.top + t.height < img.height && b.bottom >= t.height - 1f))
                Proposal(Box(b.left + t.left, b.top + t.top, b.right + t.left, b.bottom + t.top), d.score, cut)
            }
        }
    }

    /**
     * At most [MAX_BOXES], the best first. Two boxes on the same thing become one whatever class
     * each pass named, and a box cut by a tile edge loses to the whole one even with a better score.
     */
    fun merge(found: List<Proposal>, frameWidth: Int, frameHeight: Int): List<ObjectBox> {
        val minSide = min(frameWidth, frameHeight) * MIN_SIDE
        val kept = ArrayList<Proposal>()
        found.filter { min(it.box.width, it.box.height) >= minSide && it.box.area <= MAX_SHARE * frameWidth * frameHeight }
            .sortedWith(compareBy<Proposal> { it.cut }.thenByDescending { it.score })
            .forEach { p -> if (kept.none { it.box.iou(p.box) > SAME || (p.cut && covered(p.box, it.box) >= PIECE) }) kept += p }
        return kept.sortedByDescending { it.score }.take(MAX_BOXES).map { ObjectBox(it.box, it.score) }
    }

    /** Share of [part]'s area that lies inside [whole]. */
    private fun covered(part: Box, whole: Box): Float {
        val w = min(part.right, whole.right) - maxOf(part.left, whole.left)
        val h = min(part.bottom, whole.bottom) - maxOf(part.top, whole.top)
        return if (w <= 0f || h <= 0f) 0f else w * h / part.area
    }

    /** The whole frame, then squares as wide as it (smaller ones found no more); the last row and column end at the frame's edge. */
    private fun tiles(width: Int, height: Int): List<Tile> {
        val side = minOf(width, height)
        val step = maxOf(1, (side * (1f - OVERLAP)).toInt())
        return listOf(Tile(0, 0, width, height)) +
            starts(height, side, step).flatMap { y -> starts(width, side, step).map { x -> Tile(x, y, side, side) } }
    }

    /** Tile starts along one axis: 0, then every [step], the last one flush with the end. */
    internal fun starts(length: Int, side: Int, step: Int): List<Int> =
        if (side >= length) listOf(0) else (0 until length - side step step) + (length - side)

    private fun tensor(img: ArgbImage, t: Tile): FloatArray {
        val size = PicoDet.INPUT
        val long = maxOf(t.width, t.height)
        val dw = maxOf(1, size * t.width / long)
        val dh = maxOf(1, size * t.height / long)
        val x = Weights(t.width, dw)
        val y = Weights(t.height, dh)
        val out = FloatArray(3 * size * size)
        val px = img.pixels
        for (row in 0 until dh) {
            val row0 = (t.top + y.low[row]) * img.width + t.left
            val row1 = (t.top + y.high[row]) * img.width + t.left
            for (col in 0 until dw) {
                val x0 = x.low[col]; val x1 = x.high[col]
                for (ch in 0 until 3) { // B, G, R
                    val v = bilinear(px[row0 + x0], px[row0 + x1], px[row1 + x0], px[row1 + x1], 8 * ch, x.weight[col], y.weight[row])
                    out[(ch * size + row) * size + col] = (v - MEAN[ch]) * SCALE[ch]
                }
            }
        }
        return out
    }

    private val MEAN = floatArrayOf(103.53f, 116.28f, 123.675f)
    private val SCALE = floatArrayOf(0.017429f, 0.017507f, 0.017125f)
    private const val OVERLAP = 0.25f
    private const val MAX_BOXES = 12
    /** Of the frame's short side: 33 dp, a little under the smallest marked object. */
    private const val MIN_SIDE = 100f / 1080
    private const val MAX_SHARE = 0.8f
    private const val SAME = 0.5f
    private const val PIECE = 0.7f
}
