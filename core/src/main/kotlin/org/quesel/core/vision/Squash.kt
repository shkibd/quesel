package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage

/**
 * Pictures as the outline networks take them: the whole upright screen squashed to a fixed size
 * close to a phone's own shape.
 */
internal object Squash {
    /** Planar RGB, 3 x [height] x [width]: colours from 0 to 1, less [mean], over [std]. */
    fun tensor(img: ArgbImage, width: Int, height: Int, mean: FloatArray, std: FloatArray): FloatArray {
        val plane = width * height
        val out = FloatArray(3 * plane)
        val scale = FloatArray(3) { 1f / (255f * std[it]) }
        val offset = FloatArray(3) { mean[it] / std[it] }
        sample(img, width, height, 0, 0, width, height) { ch, i, v -> out[ch * plane + i] = v * scale[ch] - offset[ch] }
        return out
    }

    /**
     * The part of [img] squashed to [width] x [height] that starts at ([left], [top]) and is [w] x [h]
     * large, bilinear with pixel centres aligned: [put] gets channel, index in the part and 0 to 255.
     */
    @Suppress("LongParameterList")
    inline fun sample(img: ArgbImage, width: Int, height: Int, left: Int, top: Int, w: Int, h: Int, put: (Int, Int, Float) -> Unit) {
        val sx = img.width.toFloat() / width
        val sy = img.height.toFloat() / height
        val px = img.pixels
        for (row in 0 until h) {
            val fy = ((top + row + 0.5f) * sy - 0.5f).coerceIn(0f, (img.height - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, img.height - 1)
            val wy = fy - y0
            for (col in 0 until w) {
                val fx = ((left + col + 0.5f) * sx - 0.5f).coerceIn(0f, (img.width - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, img.width - 1)
                val wx = fx - x0
                val p00 = px[y0 * img.width + x0]; val p10 = px[y0 * img.width + x1]
                val p01 = px[y1 * img.width + x0]; val p11 = px[y1 * img.width + x1]
                for (ch in 0 until 3) {
                    val shift = 16 - ch * 8 // R, G, B from ARGB
                    val upper = ((p00 shr shift) and 0xFF) * (1 - wx) + ((p10 shr shift) and 0xFF) * wx
                    val lower = ((p01 shr shift) and 0xFF) * (1 - wx) + ((p11 shr shift) and 0xFF) * wx
                    put(ch, row * w + col, upper * (1 - wy) + lower * wy)
                }
            }
        }
    }
}
