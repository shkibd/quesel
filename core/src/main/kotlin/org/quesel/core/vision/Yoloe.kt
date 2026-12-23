package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * YOLOE-26s, prompt-free (Ultralytics, AGPL-3.0; exported for ncnn): one run over the whole screen
 * gives every thing it sees with a box, a mask, how sure it is that there is an object at all, and
 * 128 numbers that a second small network compares with 4585 names.
 */
internal object Yoloe {
    const val WIDTH = 288
    const val HEIGHT = 640
    /** The masks are a quarter of the input size. */
    const val GRID_W = WIDTH / 4
    const val GRID_H = HEIGHT / 4
    /** Numbers a name is looked up by. */
    const val NAME = 128
    /** The three finenesses the network looks at, in input pixels per place, and what it gives for each. */
    val STRIDES = intArrayOf(8, 16, 32)
    const val OUTPUTS = 4
    private const val SHAPES = 32

    /** Places less likely than this to hold an object get no name: some 200 of 3780 are left. */
    private const val MIN_OBJECT = 0.02f
    /** A find no name fits better than this is dropped. */
    private const val MIN_NAME = 0.08f
    /** Boxes this alike are one find. */
    private const val SAME_BOX = 0.85f
    private const val MAX_FINDS = 80
    /** How fast a mask ends at its box, in logits per cell. */
    private const val BOX_EDGE = 4f

    private val NONE = floatArrayOf(0f, 0f, 0f)
    private val ONE = floatArrayOf(1f, 1f, 1f)

    /** The network's picture: colours from 0 to 1. */
    fun tensor(img: ArgbImage): FloatArray = Squash.tensor(img, WIDTH, HEIGHT, NONE, ONE)

    /** One place the network takes for an object: its box in grid cells, and what its mask is mixed from. */
    class Place(val box: Box, val sure: Float, val shape: FloatArray, val name: FloatArray)

    /** The likely places of one level; the arguments are its four outputs, planes first. */
    @Suppress("LongParameterList")
    fun places(level: Int, boxes: FloatArray, sure: FloatArray, shapes: FloatArray, names: FloatArray): List<Place> {
        val stride = STRIDES[level]
        val w = WIDTH / stride; val n = w * (HEIGHT / stride)
        require(boxes.size == 4 * n && sure.size == n && shapes.size == SHAPES * n && names.size == NAME * n) { "unexpected output size at level $level" }
        val least = logit(MIN_OBJECT)
        val cells = stride / 4f
        return (0 until n).filter { sure[it] > least }.map { i ->
            val x = i % w + 0.5f; val y = i / w + 0.5f
            Place(Box((x - boxes[i]) * cells, (y - boxes[n + i]) * cells, (x + boxes[2 * n + i]) * cells, (y + boxes[3 * n + i]) * cells),
                sure[i], FloatArray(SHAPES) { shapes[it * n + i] }, FloatArray(NAME) { names[it * n + i] })
        }
    }

    /** A [place] with how well the best name of each kind fits it, as logits: [thing], [loose] (a verb, a style) and [scenery]. */
    class Named(val place: Place, val thing: Float, val loose: Float, val scenery: Float) {
        val best = max(thing, max(loose, scenery))
    }

    /** The finds to look at, the best named first, each once. */
    fun distinct(all: List<Named>): List<Named> {
        val kept = ArrayList<Named>()
        for (f in all.filter { it.best > logit(MIN_NAME) }.sortedByDescending { it.best }) {
            if (kept.size == MAX_FINDS) break
            if (kept.none { it.place.box.iou(f.place.box) > SAME_BOX }) kept += f
        }
        return kept
    }

    /** The mask of [place] as logits on the grid, ending at its box: [masks] holds 32 basic shapes to mix. */
    fun mask(place: Place, masks: FloatArray): FloatArray {
        val plane = GRID_W * GRID_H
        require(masks.size == SHAPES * plane) { "unexpected mask size" }
        val out = FloatArray(plane) { -BOX_EDGE }
        val b = place.box
        val left = (b.left - 1).toInt().coerceIn(0, GRID_W); val right = (b.right + 2).toInt().coerceIn(0, GRID_W)
        val top = (b.top - 1).toInt().coerceIn(0, GRID_H); val bottom = (b.bottom + 2).toInt().coerceIn(0, GRID_H)
        for (y in top until bottom) {
            out.fill(0f, y * GRID_W + left, y * GRID_W + right)
            for (s in 0 until SHAPES) {
                val share = place.shape[s]
                val from = s * plane + y * GRID_W
                for (x in left until right) out[y * GRID_W + x] += share * masks[from + x]
            }
            for (x in left until right) {
                // Falls to zero right at the box's side, so the line is not drawn along cells there.
                val inside = min(min(x + 0.5f - b.left, b.right - x - 0.5f), min(y + 0.5f - b.top, b.bottom - y - 0.5f))
                val i = y * GRID_W + x
                out[i] = min(out[i], BOX_EDGE * inside).coerceAtLeast(-BOX_EDGE)
            }
        }
        return out
    }

    fun logit(p: Float): Float = kotlin.math.ln(p / (1 - p))
    fun likelihood(logit: Float): Float = 1f / (1f + exp(-logit))
}
