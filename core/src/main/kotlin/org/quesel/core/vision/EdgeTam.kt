package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

/**
 * Inputs of the EdgeTAM outline networks (Meta, Apache-2.0; the RepViT encoder and SAM 2 mask
 * decoder, exported for ncnn): the whole screen squashed to [WIDTH] x [HEIGHT], close to a
 * phone's own shape, and one box prompt per detected object.
 */
object EdgeTam {
    const val WIDTH = 448
    const val HEIGHT = 1024
    /** Decoder prompt slots: two box corners, the rest padding. */
    const val POINTS = 5
    /** The decoder's mask logits are a quarter of the input size. */
    const val GRID_W = WIDTH / 4
    const val GRID_H = HEIGHT / 4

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
     * A box prompt in the decoder's input space: coordinates ([POINTS] x 2) and labels
     * ([POINTS]): the corners labelled 2 and 3 as SAM 2 expects, the rest -1 (no point).
     */
    fun boxPrompt(box: Box, frameW: Int, frameH: Int): Pair<FloatArray, FloatArray> {
        val sx = WIDTH.toFloat() / frameW
        val sy = HEIGHT.toFloat() / frameH
        val coords = FloatArray(POINTS * 2)
        val labels = FloatArray(POINTS) { -1f }
        coords[0] = box.left * sx; coords[1] = box.top * sy
        coords[2] = box.right * sx; coords[3] = box.bottom * sy
        labels[0] = 2f; labels[1] = 3f
        return coords to labels
    }

    /** The object's box in logit-grid cells, grown by [grow] of its size on every side (masks may reach a little past a tight box). */
    fun gridWindow(box: Box, frameW: Int, frameH: Int, grow: Float = 0.12f): Box {
        val sx = GRID_W.toFloat() / frameW
        val sy = GRID_H.toFloat() / frameH
        val gx = (box.right - box.left) * grow
        val gy = (box.bottom - box.top) * grow
        return Box((box.left - gx) * sx, (box.top - gy) * sy, (box.right + gx) * sx, (box.bottom + gy) * sy)
    }
}
