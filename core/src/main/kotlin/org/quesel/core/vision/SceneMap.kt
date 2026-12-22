package org.quesel.core.vision

import org.quesel.core.geom.Weights
import org.quesel.core.geom.bilinear
import org.quesel.core.ocr.ArgbImage
import kotlin.math.exp

/**
 * What kind of thing each place of a screen shows, from TopFormer's 150 ADE20K classes on a coarse
 * grid. Two uses: how much of an outline is only sky, ground, water or wall, and the whole shapes
 * of the things that are not (a person, a car, a mountain), to ask the outline network about.
 */
class SceneMap private constructor(private val width: Int, private val height: Int,
                                   private val background: FloatArray, private val kind: IntArray) {
    /** How likely cell ([x], [y]) of the [ObjectMask] grid is sky, ground, water or wall: 0..1. */
    fun background(x: Int, y: Int): Float = background[y / CELL * width + x / CELL]

    /** The connected shapes of one kind each, and those of everything that is not background, inside pictures. */
    fun shapes(inPicture: (x: Int, y: Int) -> Boolean): List<ObjectMask> {
        val w = width * CELL; val h = height * CELL
        val shown = BooleanArray(w * h) { inPicture(it % w, it / w) }
        fun cell(i: Int) = i / w / CELL * width + i % w / CELL
        val out = ArrayList<ObjectMask>()
        parts(w, h, out) { i -> kind[cell(i)].takeIf { shown[i] && it !in BACKGROUND } ?: NOTHING }
        parts(w, h, out) { i -> if (shown[i] && background[cell(i)] < 0.5f) 0 else NOTHING }
        return out
    }

    private fun parts(w: Int, h: Int, out: MutableList<ObjectMask>, of: (Int) -> Int) {
        val label = IntArray(w * h) { of(it) }
        val queue = IntArray(w * h)
        for (start in label.indices) {
            val v = label[start]
            if (v == NOTHING) continue
            var head = 0
            var tail = 0
            fun add(i: Int) { if (label[i] == v) { label[i] = NOTHING; queue[tail++] = i } }
            add(start)
            while (head < tail) {
                val i = queue[head++]
                if (i % w > 0) add(i - 1)
                if (i % w < w - 1) add(i + 1)
                if (i >= w) add(i - w)
                if (i < w * (h - 1)) add(i + w)
            }
            if (tail >= MIN_CELLS) out += ObjectMask.ofCells(queue, 0, tail, w, h)
        }
    }

    /** One look over [img]: its [jobs] can run in any order and side by side; when all have, [map] has the answer. */
    class Survey(private val img: ArgbImage) {
        // Overlapping squares as wide as the screen: three for a phone.
        private val side = minOf(img.width, img.height)
        private val starts = ObjectBoxes.starts(img.height, side, side * 5 / 8)
        private val answers = arrayOfNulls<FloatArray>(starts.size)

        /**
         * [run] takes a planar RGB tensor of [INPUT] squared and returns the network's outputs with
         * their shapes; the one with [CLASSES] planes of [OUTPUT] squared logits is the map (ncnn
         * also lists a tensor inside the network that nothing reads).
         */
        fun jobs(run: (FloatArray) -> List<Pair<FloatArray, IntArray>>): List<() -> Unit> = starts.mapIndexed { i, top ->
            {
                answers[i] = run(tensor(img, top, img.width, side))
                    .first { it.second.contentEquals(intArrayOf(CLASSES, OUTPUT, OUTPUT)) }.first.also(::likelihood)
            }
        }

        fun map(): SceneMap {
            val w = EdgeTam.GRID_W / CELL; val h = EdgeTam.GRID_H / CELL
            val sum = FloatArray(CLASSES * w * h)
            for ((i, top) in starts.withIndex()) answers[i]?.let { a -> add(a, w, h, sum) { y -> ((y + 0.5f) * img.height / h - top) / side } }
            val kind = IntArray(w * h)
            val background = FloatArray(w * h)
            for (i in 0 until w * h) {
                var all = 0f; var back = 0f; var best = 0
                for (c in 0 until CLASSES) {
                    val v = sum[c * w * h + i]
                    all += v
                    if (c in BACKGROUND) back += v
                    if (v > sum[best * w * h + i]) best = c
                }
                kind[i] = best
                background[i] = if (all > 0f) back / all else 0f
            }
            return SceneMap(w, h, background, kind)
        }
    }

    companion object {
        /** The network's square input and the grid of its answer. */
        const val INPUT = 512
        const val OUTPUT = 64
        const val CLASSES = 150
        /** This map has one cell for this many cells of the mask grid, each way. */
        private const val CELL = 2
        private const val MIN_CELLS = 60
        private const val NOTHING = -1
        /** A logit this far under the best one is worth nothing: saves nearly all of the exponentials. */
        private const val NEGLIGIBLE = -10f
        private const val NOWHERE = 0.005f

        /** ADE20K: wall, sky, floor, ceiling, road, grass, sidewalk, earth, water, sea, field, sand, path, runway, river, dirt track, land, lake. */
        private val BACKGROUND = setOf(0, 2, 3, 5, 6, 9, 11, 13, 21, 26, 29, 46, 52, 54, 60, 91, 94, 128)
        private val MEAN = floatArrayOf(123.675f, 116.28f, 103.53f)
        private val STD = floatArrayOf(58.395f, 57.12f, 57.375f)

        /** Softmax over the classes of every cell, in place. */
        private fun likelihood(a: FloatArray) {
            val plane = OUTPUT * OUTPUT
            require(a.size == CLASSES * plane) { "the scene network returned ${a.size} values" }
            // Class by class, as the numbers lie in memory: cell by cell takes several times as long.
            val max = FloatArray(plane) { Float.NEGATIVE_INFINITY }
            for (i in a.indices) max[i % plane] = maxOf(max[i % plane], a[i])
            val sum = FloatArray(plane)
            for (i in a.indices) {
                val under = a[i] - max[i % plane]
                val e = if (under > NEGLIGIBLE) exp(under) else 0f
                a[i] = e; sum[i % plane] += e
            }
            for (i in a.indices) a[i] /= sum[i % plane]
        }

        /**
         * Adds one square's answer to the class [sum]s of a [w] x [h] map; [place] is where in the
         * square a row lies (0..1). Where two squares overlap, the one further inside counts more.
         */
        private fun add(a: FloatArray, w: Int, h: Int, sum: FloatArray, place: (Int) -> Float) {
            val at = FloatArray(h, place)
            val columns = FloatArray(w) { ((it + 0.5f) / w * OUTPUT - 0.5f).coerceIn(0f, OUTPUT - 1f) }
            val plane = OUTPUT * OUTPUT
            for (c in 0 until CLASSES) {
                // Most classes are nowhere in a square.
                if ((c * plane until (c + 1) * plane).all { a[it] < NOWHERE }) continue
                for (y in 0 until h) if (at[y] > 0f && at[y] < 1f) {
                    val weight = minOf(at[y], 1f - at[y])
                    val fy = (at[y] * OUTPUT - 0.5f).coerceIn(0f, OUTPUT - 1f)
                    val y0 = minOf(fy.toInt(), OUTPUT - 2); val wy = fy - y0
                    val row = c * plane + y0 * OUTPUT
                    for (x in 0 until w) {
                        val x0 = minOf(columns[x].toInt(), OUTPUT - 2); val wx = columns[x] - x0
                        val upper = a[row + x0] * (1 - wx) + a[row + x0 + 1] * wx
                        val lower = a[row + OUTPUT + x0] * (1 - wx) + a[row + OUTPUT + x0 + 1] * wx
                        sum[(c * h + y) * w + x] += weight * (upper * (1 - wy) + lower * wy)
                    }
                }
            }
        }

        private fun tensor(img: ArgbImage, top: Int, w: Int, h: Int): FloatArray {
            val x = Weights(w, INPUT)
            val y = Weights(h, INPUT)
            val out = FloatArray(3 * INPUT * INPUT)
            val px = img.pixels
            for (row in 0 until INPUT) {
                val row0 = (top + y.low[row]) * img.width
                val row1 = (top + y.high[row]) * img.width
                for (col in 0 until INPUT) {
                    val x0 = x.low[col]; val x1 = x.high[col]
                    for (ch in 0 until 3) { // R, G, B
                        val v = bilinear(px[row0 + x0], px[row0 + x1], px[row1 + x0], px[row1 + x1], 16 - 8 * ch, x.weight[col], y.weight[row])
                        out[(ch * INPUT + row) * INPUT + col] = (v - MEAN[ch]) / STD[ch]
                    }
                }
            }
            return out
        }
    }
}
