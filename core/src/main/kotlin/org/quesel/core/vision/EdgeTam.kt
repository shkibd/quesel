package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.geom.Region
import org.quesel.core.ocr.ArgbImage

/**
 * Inputs of the EdgeTAM outline networks (Meta, Apache-2.0; the RepViT encoder and SAM 2 mask
 * decoder, exported for ncnn): the whole screen squashed to [WIDTH] x [HEIGHT], close to a
 * phone's own shape, and one point prompt per question "what is the object here?".
 */
object EdgeTam {
    const val WIDTH = 448
    const val HEIGHT = 1024
    /** Decoder prompt slots: one point, the rest padding. */
    const val POINTS = 5
    /** The decoder's mask logits are a quarter of the input size. */
    const val GRID_W = WIDTH / 4
    const val GRID_H = HEIGHT / 4

    /** Images between these height-to-width ratios are squashed to the input as they are. */
    private const val SQUAREST = 1.3f
    private const val TALLEST = 2.6f

    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** The encoder's planar RGB tensor (3 x [HEIGHT] x [WIDTH]), bilinear with pixel centres aligned, ImageNet-normalised. */
    fun tensor(img: ArgbImage): FloatArray {
        val plane = WIDTH * HEIGHT
        val out = FloatArray(3 * plane)
        val sx = img.width.toFloat() / WIDTH
        val sy = img.height.toFloat() / HEIGHT
        val px = img.pixels
        val scale = FloatArray(3) { 1f / (255f * STD[it]) }
        val offset = FloatArray(3) { MEAN[it] / STD[it] }
        for (row in 0 until HEIGHT) {
            val fy = ((row + 0.5f) * sy - 0.5f).coerceIn(0f, (img.height - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, img.height - 1)
            val wy = fy - y0
            for (col in 0 until WIDTH) {
                val fx = ((col + 0.5f) * sx - 0.5f).coerceIn(0f, (img.width - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, img.width - 1)
                val wx = fx - x0
                val p00 = px[y0 * img.width + x0]; val p10 = px[y0 * img.width + x1]
                val p01 = px[y1 * img.width + x0]; val p11 = px[y1 * img.width + x1]
                val o = row * WIDTH + col
                for (ch in 0 until 3) {
                    val shift = 16 - ch * 8 // R, G, B from ARGB
                    val top = ((p00 shr shift) and 0xFF) * (1 - wx) + ((p10 shr shift) and 0xFF) * wx
                    val bottom = ((p01 shr shift) and 0xFF) * (1 - wx) + ((p11 shr shift) and 0xFF) * wx
                    out[ch * plane + o] = (top * (1 - wy) + bottom * wy) * scale[ch] - offset[ch]
                }
            }
        }
        return out
    }

    /**
     * The part of a [width] x [height] image to look at for a tap at ([x], [y]): all of an upright
     * screen, but only a window around the finger in a landscape screen or a long screenshot,
     * which would be squashed beyond recognition.
     */
    fun window(width: Int, height: Int, x: Float, y: Float): Region {
        val w = minOf(width, (height / SQUAREST).toInt()).coerceAtLeast(1)
        val h = minOf(height, (width * TALLEST).toInt()).coerceAtLeast(1)
        return Region((x - w / 2f).toInt().coerceIn(0, width - w), (y - h / 2f).toInt().coerceIn(0, height - h), w, h)
    }

    /** The object at ([x], [y]) in frame pixels as a decoder prompt: coordinates and labels, the unused slots labelled -1. */
    fun pointPrompt(x: Float, y: Float, frameW: Int, frameH: Int): Pair<FloatArray, FloatArray> =
        prompt(floatArrayOf(x * WIDTH / frameW, y * HEIGHT / frameH), 1f)

    /** The object in [box] (frame pixels) as a decoder prompt: its two corners. */
    fun boxPrompt(box: Box, frameW: Int, frameH: Int): Pair<FloatArray, FloatArray> = prompt(
        floatArrayOf(box.left * WIDTH / frameW, box.top * HEIGHT / frameH, box.right * WIDTH / frameW, box.bottom * HEIGHT / frameH), 2f, 3f,
    )

    private fun prompt(points: FloatArray, vararg kinds: Float): Pair<FloatArray, FloatArray> =
        points.copyOf(POINTS * 2) to FloatArray(POINTS) { kinds.getOrElse(it) { -1f } }
}
