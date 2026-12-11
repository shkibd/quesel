package org.quesel.core.verify.ocr

import org.quesel.core.geom.bilinear
import org.quesel.core.ocr.ArgbImage
import kotlin.math.floor

/** The pre-3.6.3 `ImageOps.cropToTensor` (commit d72b8c2), copied unchanged. */
object OldHotImageOps {
    private const val REC_SCALE = 1.0f / 127.5f

    /**
     * Samples a quad into a normalised BGR CHW crop of [targetW] x [targetH]. [out] is filled
     * from its start; it must hold three planes of [targetH] x [targetW].
     */
    @Suppress("LongParameterList")
    fun cropToTensor(
        src: ArgbImage,
        cropW: Int,
        cropH: Int,
        targetW: Int,
        targetH: Int,
        rotated: Boolean,
        transform: DoubleArray,
        out: FloatArray,
    ) {
        val plane = targetH * targetW
        require(out.size >= 3 * plane) { "output tensor is too small" }
        val scaleX = if (rotated) cropH.toDouble() / targetW else cropW.toDouble() / targetW
        val scaleY = if (rotated) cropW.toDouble() / targetH else cropH.toDouble() / targetH
        val srcW = src.width
        val srcH = src.height
        val srcPixels = src.pixels
        val maxX = srcW - 1
        val maxY = srcH - 1
        // Only an exactly affine transform maps crop coordinates without a division: its
        // denominator is exactly 1.0, so the fast path is byte-identical to the projective one.
        // Most axis-aligned screenshot text boxes solve this way; a quad whose float corners
        // leave tiny projective noise takes the projective path.
        val affine = transform[6] == 0.0 && transform[7] == 0.0

        var index = 0
        for (ty in 0 until targetH) {
            val cy = (ty + 0.5) * scaleY - 0.5
            for (tx in 0 until targetW) {
                val cx = (tx + 0.5) * scaleX - 0.5
                val ox: Double
                val oy: Double
                if (rotated) {
                    // np.rot90: rotated (x, y) comes from crop (y, width - 1 - x).
                    ox = cropW - 1.0 - cy
                    oy = cx
                } else {
                    ox = cx
                    oy = cy
                }
                var sx: Double
                var sy: Double
                if (affine) {
                    sx = transform[0] * ox + transform[1] * oy + transform[2]
                    sy = transform[3] * ox + transform[4] * oy + transform[5]
                } else {
                    val denominator = transform[6] * ox + transform[7] * oy + 1.0
                    sx = (transform[0] * ox + transform[1] * oy + transform[2]) / denominator
                    sy = (transform[3] * ox + transform[4] * oy + transform[5]) / denominator
                }
                if (sx < 0.0) sx = 0.0 else if (sx > maxX) sx = maxX.toDouble()
                if (sy < 0.0) sy = 0.0 else if (sy > maxY) sy = maxY.toDouble()

                val ix = floor(sx).toInt()
                val iy = floor(sy).toInt()
                val ix1 = if (ix < maxX) ix + 1 else maxX
                val iy1 = if (iy < maxY) iy + 1 else maxY
                val fx = (sx - ix).toFloat()
                val fy = (sy - iy).toFloat()
                val row0 = iy * srcW
                val row1 = iy1 * srcW
                val p00 = srcPixels[row0 + ix]
                val p10 = srcPixels[row0 + ix1]
                val p01 = srcPixels[row1 + ix]
                val p11 = srcPixels[row1 + ix1]
                out[index] = bilinear(p00, p10, p01, p11, 0, fx, fy) * REC_SCALE - 1.0f
                out[index + plane] = bilinear(p00, p10, p01, p11, 8, fx, fy) * REC_SCALE - 1.0f
                out[index + 2 * plane] = bilinear(p00, p10, p01, p11, 16, fx, fy) * REC_SCALE - 1.0f
                index++
            }
        }
    }
}
