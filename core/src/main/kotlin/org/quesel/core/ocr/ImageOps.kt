package org.quesel.core.ocr

import kotlin.math.abs
import kotlin.math.floor

/** Bilinear image sampling and conversion to the normalised BGR CHW tensors used by Paddle. */
internal object ImageOps {

    private const val B_SCALE = 1.0f / (255.0f * 0.229f)
    private const val G_SCALE = 1.0f / (255.0f * 0.224f)
    private const val R_SCALE = 1.0f / (255.0f * 0.225f)
    private const val B_OFFSET = -0.485f / 0.229f
    private const val G_OFFSET = -0.456f / 0.224f
    private const val R_OFFSET = -0.406f / 0.225f
    private const val REC_SCALE = 1.0f / 127.5f

    /** Resizes to BGR CHW and applies the detector normalisation. */
    fun resizeToBgrTensor(src: ArgbImage, dstW: Int, dstH: Int, out: FloatArray) {
        val plane = dstW * dstH
        require(out.size >= 3 * plane) { "output tensor is too small" }
        val srcW = src.width
        val srcH = src.height
        val srcPixels = src.pixels

        val x0 = IntArray(dstW)
        val x1 = IntArray(dstW)
        val wx = FloatArray(dstW)
        fillWeights(srcW, dstW, x0, x1, wx)
        val y0 = IntArray(dstH)
        val y1 = IntArray(dstH)
        val wy = FloatArray(dstH)
        fillWeights(srcH, dstH, y0, y1, wy)

        var o = 0
        for (y in 0 until dstH) {
            val row0 = y0[y] * srcW
            val row1 = y1[y] * srcW
            val fy = wy[y]
            for (x in 0 until dstW) {
                val p00 = srcPixels[row0 + x0[x]]
                val p10 = srcPixels[row0 + x1[x]]
                val p01 = srcPixels[row1 + x0[x]]
                val p11 = srcPixels[row1 + x1[x]]
                val fx = wx[x]
                out[o] = channel(p00, p10, p01, p11, 0, fx, fy) * B_SCALE + B_OFFSET
                out[plane + o] = channel(p00, p10, p01, p11, 8, fx, fy) * G_SCALE + G_OFFSET
                out[2 * plane + o] = channel(p00, p10, p01, p11, 16, fx, fy) * R_SCALE + R_OFFSET
                o++
            }
        }
    }

    /**
     * Homography mapping crop coordinates (0,0)-(width,height) to [quad]. The returned array is
     * [a, b, c, d, e, f, g, h] with sx = (a*x + b*y + c) / (g*x + h*y + 1), sy likewise.
     */
    fun homography(quad: Quad, width: Double, height: Double): DoubleArray {
        val dstX = doubleArrayOf(0.0, width, width, 0.0)
        val dstY = doubleArrayOf(0.0, 0.0, height, height)
        val matrix = Array(8) { DoubleArray(9) }
        for (k in 0 until 4) {
            val x = dstX[k]
            val y = dstY[k]
            val u = quad.xs[k].toDouble()
            val v = quad.ys[k].toDouble()
            // Fill the two rows in place: the old doubleArrayOf rows replaced the allocated ones,
            // so every line left 16 small arrays for the collector.
            val first = matrix[2 * k]
            first[0] = x; first[1] = y; first[2] = 1.0
            first[6] = -x * u; first[7] = -y * u; first[8] = u
            val second = matrix[2 * k + 1]
            second[3] = x; second[4] = y; second[5] = 1.0
            second[6] = -x * v; second[7] = -y * v; second[8] = v
        }
        for (column in 0 until 8) {
            var pivot = column
            for (row in column + 1 until 8) {
                if (abs(matrix[row][column]) > abs(matrix[pivot][column])) pivot = row
            }
            if (abs(matrix[pivot][column]) < 1e-12) return affineFallback(quad, width, height)
            if (pivot != column) {
                val tmp = matrix[pivot]
                matrix[pivot] = matrix[column]
                matrix[column] = tmp
            }
            val divisor = matrix[column][column]
            for (c in column until 9) matrix[column][c] /= divisor
            for (row in 0 until 8) {
                if (row == column) continue
                val factor = matrix[row][column]
                if (factor == 0.0) continue
                for (c in column until 9) matrix[row][c] -= factor * matrix[column][c]
            }
        }
        return DoubleArray(8) { matrix[it][8] }
    }

    /**
     * Samples a quad into a normalised BGR CHW crop of [targetW] x [targetH], with a row stride of
     * [outStride]. [outOffset] points at the first channel plane for this batch item.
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
        outOffset: Int,
        outStride: Int,
    ) {
        val plane = targetH * outStride
        val scaleX = if (rotated) cropH.toDouble() / targetW else cropW.toDouble() / targetW
        val scaleY = if (rotated) cropW.toDouble() / targetH else cropH.toDouble() / targetH
        val srcW = src.width
        val srcH = src.height
        val srcPixels = src.pixels
        val maxX = srcW - 1
        val maxY = srcH - 1

        var index = outOffset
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
                val denominator = transform[6] * ox + transform[7] * oy + 1.0
                var sx = (transform[0] * ox + transform[1] * oy + transform[2]) / denominator
                var sy = (transform[3] * ox + transform[4] * oy + transform[5]) / denominator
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
                out[index] = channel(p00, p10, p01, p11, 0, fx, fy) * REC_SCALE - 1.0f
                out[index + plane] = channel(p00, p10, p01, p11, 8, fx, fy) * REC_SCALE - 1.0f
                out[index + 2 * plane] = channel(p00, p10, p01, p11, 16, fx, fy) * REC_SCALE - 1.0f
                index++
            }
            index += outStride - targetW
        }
    }

    private fun fillWeights(srcSize: Int, dstSize: Int, low: IntArray, high: IntArray, weight: FloatArray) {
        val scale = srcSize.toDouble() / dstSize
        val max = srcSize - 1
        for (i in 0 until dstSize) {
            var value = (i + 0.5) * scale - 0.5
            if (value < 0.0) value = 0.0 else if (value > max) value = max.toDouble()
            val lo = floor(value).toInt()
            val hi = if (lo < max) lo + 1 else max
            low[i] = lo
            high[i] = hi
            weight[i] = (value - lo).toFloat()
        }
    }

    private fun channel(
        p00: Int,
        p10: Int,
        p01: Int,
        p11: Int,
        shift: Int,
        fx: Float,
        fy: Float,
    ): Float {
        val c00 = (p00 ushr shift) and 0xFF
        val c10 = (p10 ushr shift) and 0xFF
        val c01 = (p01 ushr shift) and 0xFF
        val c11 = (p11 ushr shift) and 0xFF
        val top = c00 + (c10 - c00) * fx
        val bottom = c01 + (c11 - c01) * fx
        return top + (bottom - top) * fy
    }

    private fun affineFallback(quad: Quad, width: Double, height: Double): DoubleArray {
        val ax = (quad.xs[1] - quad.xs[0]) / width
        val bx = (quad.xs[3] - quad.xs[0]) / height
        val ay = (quad.ys[1] - quad.ys[0]) / width
        val by = (quad.ys[3] - quad.ys[0]) / height
        return doubleArrayOf(
            ax.toDouble(),
            bx.toDouble(),
            quad.xs[0].toDouble(),
            ay.toDouble(),
            by.toDouble(),
            quad.ys[0].toDouble(),
            0.0,
            0.0,
        )
    }
}
