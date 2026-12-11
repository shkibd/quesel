package org.quesel.core.ocr

import kotlin.math.floor

/**
 * The perspective and affine crop sampler behind [ImageOps.cropToTensor]. It lives in its own
 * file so [ImageOps] stays inside the gate line budget; the sampling expressions are unchanged
 * from 7b16e4b and the equivalence tests compare them bit for bit.
 */
internal object CropSampler {

    private const val REC_SCALE = 1.0f / 127.5f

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
        columnX: DoubleArray?,
    ) {
        val plane = targetH * targetW
        require(out.size >= 3 * plane) { "output tensor is too small" }
        val scaleX = if (rotated) cropH.toDouble() / targetW else cropW.toDouble() / targetW
        val scaleY = if (rotated) cropW.toDouble() / targetH else cropH.toDouble() / targetH
        val pixels = src.pixels
        val srcW = src.width
        val maxX = srcW - 1
        val maxY = src.height - 1
        // The crop x of a column is row- and transform-independent: computing the identical
        // expression once keeps every sample bit-for-bit the same.
        val cx = if (columnX != null && columnX.size >= targetW) columnX else DoubleArray(targetW)
        for (tx in 0 until targetW) {
            cx[tx] = (tx + 0.5) * scaleX - 0.5
        }
        val t0 = transform[0]
        val t1 = transform[1]
        val t2 = transform[2]
        val t3 = transform[3]
        val t4 = transform[4]
        val t5 = transform[5]
        val t6 = transform[6]
        val t7 = transform[7]
        val affine = t6 == 0.0 && t7 == 0.0
        // The rotated branch is hoisted out of the pixel loop. In that case the source x is a
        // function of the row and the source y of the column, so one term per row is constant.
        if (rotated) {
            for (ty in 0 until targetH) {
                val cy = (ty + 0.5) * scaleY - 0.5
                val ox = cropW - 1.0 - cy // np.rot90: crop (y, width - 1 - x)
                val oxX = t0 * ox
                val oxY = t3 * ox
                val oxW = t6 * ox
                for (tx in 0 until targetW) {
                    val oy = cx[tx]
                    val sx = oxX + t1 * oy + t2
                    val sy = oxY + t4 * oy + t5
                    if (affine) {
                        sample(pixels, srcW, maxX, maxY, sx, sy, out, ty * targetW + tx, plane)
                    } else {
                        val denominator = oxW + t7 * oy + 1.0
                        sample(
                            pixels, srcW, maxX, maxY, sx / denominator, sy / denominator,
                            out, ty * targetW + tx, plane,
                        )
                    }
                }
            }
        } else {
            for (ty in 0 until targetH) {
                val cy = (ty + 0.5) * scaleY - 0.5
                val oyX = t1 * cy
                val oyY = t4 * cy
                val oyW = t7 * cy
                for (tx in 0 until targetW) {
                    val ox = cx[tx]
                    val sx = t0 * ox + oyX + t2
                    val sy = t3 * ox + oyY + t5
                    if (affine) {
                        sample(pixels, srcW, maxX, maxY, sx, sy, out, ty * targetW + tx, plane)
                    } else {
                        val denominator = t6 * ox + oyW + 1.0
                        sample(
                            pixels, srcW, maxX, maxY, sx / denominator, sy / denominator,
                            out, ty * targetW + tx, plane,
                        )
                    }
                }
            }
        }
    }

    /** Clamps one source point, samples it and writes the three normalised channels. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun sample(
        pixels: IntArray, srcW: Int, maxX: Int, maxY: Int,
        sxIn: Double, syIn: Double, out: FloatArray, index: Int, plane: Int,
    ) {
        var sx = sxIn
        var sy = syIn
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
        val p00 = pixels[row0 + ix]
        val p10 = pixels[row0 + ix1]
        val p01 = pixels[row1 + ix]
        val p11 = pixels[row1 + ix1]
        var shift = 0
        var o = index
        while (shift <= 16) {
            val c00 = (p00 ushr shift) and 0xFF
            val c10 = (p10 ushr shift) and 0xFF
            val c01 = (p01 ushr shift) and 0xFF
            val c11 = (p11 ushr shift) and 0xFF
            val top = c00 + (c10 - c00) * fx
            val bottom = c01 + (c11 - c01) * fx
            out[o] = (top + (bottom - top) * fy) * REC_SCALE - 1.0f
            o += plane
            shift += 8
        }
    }
}
