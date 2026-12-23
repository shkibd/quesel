package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage
import kotlin.math.exp

/**
 * Moves a mask's edge onto the picture's own edges. The network answers on a coarse grid (a cell
 * is some 10 screen pixels wide), so its line wobbles around the real one; a guided filter (He,
 * Sun, Tang 2010) redraws the mask four times finer as a local function of the picture's colours.
 */
internal object EdgeSnap {
    /** The picture is looked at in this size, whatever grid the mask is on. */
    const val WIDTH = 448
    const val HEIGHT = 1024
    /** Reach of the filter in picture pixels, and how much colour change counts as an edge (colours from 0 to 1). */
    private const val R = 4
    private const val FLAT = 0.0001f
    /** Worked through in tiles: most of a mask is far from its edge and needs no work. */
    private const val TILE = 64
    private const val PAD = 2 * R
    private const val SIDE = TILE + 2 * PAD
    /** Steps per logit in [pack], which covers -8..8: beyond that a cell is certain anyway. */
    private const val STEPS = 16f
    private const val CERTAIN = 0.02f
    /** How far a drawn line may be from the exact one, in picture pixels: below what anyone can see. */
    private const val SLACK = 0.35f
    private val SHARES = FloatArray(2 * R + 2) { if (it == 0) 0f else 1f / it }

    /** One grid of logits in a quarter of the memory. */
    fun pack(logits: FloatArray, offset: Int, cells: Int): ByteArray =
        ByteArray(cells) { (logits[offset + it] * STEPS).coerceIn(-127f, 127f).toInt().toByte() }

    /**
     * The outline of the largest part of [packed], in picture pixels ([WIDTH] x [HEIGHT]); null when
     * nothing is left of it. [img] is the whole of what the mask's grid covers, [within] a mask that
     * holds all of [packed].
     */
    fun line(packed: ByteArray, within: ObjectMask, img: ArgbImage, workers: OutlineNet.Workers): FloatArray? {
        val sx = WIDTH.toFloat() / within.width; val sy = HEIGHT.toFloat() / within.height
        val left = ((within.left - 2) * sx).toInt().coerceAtLeast(0); val right = ((within.right + 2) * sx).toInt().coerceAtMost(WIDTH)
        val top = ((within.top - 2) * sy).toInt().coerceAtLeast(0); val bottom = ((within.bottom + 2) * sy).toInt().coerceAtMost(HEIGHT)
        val w = right - left
        val out = FloatArray(w * (bottom - top))
        val tiles = (top until bottom step TILE).flatMap { y -> (left until right step TILE).map { x -> y * WIDTH + x } }
        // Each worker with buffers of its own, for every n-th tile: the work lies along the edge, so this spreads it evenly.
        workers.all((0 until minOf(workers.count, tiles.size)).map { first -> {
            val tile = Tile(packed, within.width, within.height, img)
            for (i in first until tiles.size step workers.count) {
                val y = tiles[i] / WIDTH; val x = tiles[i] % WIDTH
                tile.filter(x, y, minOf(TILE, right - x), minOf(TILE, bottom - y), out, (y - top) * w + x - left, w)
            }
        } })
        val loop = MaskOutline.trace(out, w, bottom - top) ?: return null
        for (i in loop.indices) loop[i] += if (i % 2 == 0) left else top
        return MaskOutline.simplify(loop, SLACK)
    }

    /** The buffers of one tile with its surroundings, used again for the next. */
    private class Tile(private val packed: ByteArray, private val cols: Int, private val rows: Int, private val img: ArgbImage) {
        private val sx = cols.toFloat() / WIDTH
        private val sy = rows.toFloat() / HEIGHT
        private val mask = FloatArray(SIDE * SIDE)
        private val colour = Array(3) { FloatArray(SIDE * SIDE) }
        private val means = Array(3) { FloatArray(SIDE * SIDE) }
        private val spread = Array(6) { FloatArray(SIDE * SIDE) }
        private val shared = Array(3) { FloatArray(SIDE * SIDE) }
        private val average = FloatArray(SIDE * SIDE)
        private val sums = FloatArray(SIDE * SIDE)
        private val column = FloatArray(SIDE)
        private var w = 0
        private var h = 0

        /** Writes the tile at ([x], [y]) to [out], as inside (above 0) or outside. */
        fun filter(x: Int, y: Int, tw: Int, th: Int, out: FloatArray, at: Int, stride: Int) {
            val x0 = maxOf(0, x - PAD); val y0 = maxOf(0, y - PAD)
            w = minOf(WIDTH, x + tw + PAD) - x0; h = minOf(HEIGHT, y + th + PAD) - y0
            var low = 1f; var high = 0f
            for (j in 0 until h) for (i in 0 until w) {
                val p = inside(x0 + i, y0 + j)
                mask[j * w + i] = p
                if (p < low) low = p
                if (p > high) high = p
            }
            val certain = low > 1 - CERTAIN || high < CERTAIN
            if (!certain) redraw(x0, y0)
            for (j in 0 until th) for (i in 0 until tw) out[at + j * stride + i] = mask[(y - y0 + j) * w + x - x0 + i] - 0.5f
        }

        /** The mask's likelihood at a picture pixel, read between the grid's cells. */
        private fun inside(x: Int, y: Int): Float {
            val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, cols - 1f); val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, rows - 1f)
            val cx = fx.toInt(); val cy = fy.toInt()
            val nx = minOf(cx + 1, cols - 1); val ny = minOf(cy + 1, rows - 1)
            val upper = packed[cy * cols + cx] * (1 - (fx - cx)) + packed[cy * cols + nx] * (fx - cx)
            val lower = packed[ny * cols + cx] * (1 - (fx - cx)) + packed[ny * cols + nx] * (fx - cx)
            return 1f / (1f + exp(-(upper * (1 - (fy - cy)) + lower * (fy - cy)) / STEPS))
        }

        /** mask = a * colour + b around every pixel, with the a and b that fit there best. */
        private fun redraw(x0: Int, y0: Int) {
            val n = w * h
            Squash.sample(img, WIDTH, HEIGHT, x0, y0, w, h) { c, i, v -> colour[c][i] = v / 255f }
            for (c in 0 until 3) {
                colour[c].copyInto(means[c], 0, 0, n); blur(means[c])
            }
            mask.copyInto(average, 0, 0, n); blur(average)
            var k = 0
            for (c in 0 until 3) {
                together(colour[c], mask, means[c], average, shared[c])
                for (d in c until 3) together(colour[c], colour[d], means[c], means[d], spread[k++])
            }
            val (rr, rg, rb, gg, gb) = spread
            val bb = spread[5]
            for (i in 0 until n) {
                // Cramer's rule in doubles: the colours of a photo go nearly together, which leaves little of a float.
                val a = rr[i].toDouble() + FLAT; val b = rg[i].toDouble(); val c = rb[i].toDouble()
                val d = gg[i].toDouble() + FLAT; val e = gb[i].toDouble(); val f = bb[i].toDouble() + FLAT
                val c0 = d * f - e * e; val c1 = c * e - b * f; val c2 = b * e - c * d
                val det = a * c0 + b * c1 + c * c2
                val x = shared[0][i]; val y = shared[1][i]; val z = shared[2][i]
                val ar = ((c0 * x + c1 * y + c2 * z) / det).toFloat()
                val ag = ((c1 * x + (a * f - c * c) * y + (b * c - a * e) * z) / det).toFloat()
                val ab = ((c2 * x + (b * c - a * e) * y + (a * d - b * b) * z) / det).toFloat()
                shared[0][i] = ar; shared[1][i] = ag; shared[2][i] = ab
                average[i] -= ar * means[0][i] + ag * means[1][i] + ab * means[2][i]
            }
            for (c in 0 until 3) blur(shared[c])
            blur(average)
            for (i in 0 until n) mask[i] = shared[0][i] * colour[0][i] + shared[1][i] * colour[1][i] + shared[2][i] * colour[2][i] + average[i]
        }

        /** How [a] and [b] vary together around every pixel. */
        private fun together(a: FloatArray, b: FloatArray, meanA: FloatArray, meanB: FloatArray, out: FloatArray) {
            for (i in 0 until w * h) out[i] = a[i] * b[i]
            blur(out)
            for (i in 0 until w * h) out[i] -= meanA[i] * meanB[i]
        }

        /** Means over squares of [R] pixels to every side, over what there is of them at the screen's edges. */
        private fun blur(v: FloatArray) {
            for (j in 0 until h) {
                val at = j * w
                var sum = 0f
                for (i in 0 until minOf(R, w)) sum += v[at + i]
                for (i in 0 until w) {
                    if (i + R < w) sum += v[at + i + R]
                    if (i - R - 1 >= 0) sum -= v[at + i - R - 1]
                    sums[at + i] = sum * share(i, w)
                }
            }
            // Down the columns too, but all of them row by row, as they lie in memory.
            column.fill(0f, 0, w)
            for (j in 0 until minOf(R, h)) for (i in 0 until w) column[i] += sums[j * w + i]
            for (j in 0 until h) {
                val at = j * w
                if (j + R < h) for (i in 0 until w) column[i] += sums[at + R * w + i]
                if (j - R - 1 >= 0) for (i in 0 until w) column[i] -= sums[at - (R + 1) * w + i]
                val share = share(j, h)
                for (i in 0 until w) v[at + i] = column[i] * share
            }
        }

        /** One over how many of [n] places lie within [R] of place [i]. */
        private fun share(i: Int, n: Int): Float = SHARES[minOf(n - 1, i + R) - maxOf(0, i - R) + 1]
    }
}
