package org.quesel.core.ocr

import org.quesel.core.geom.Weights
import org.quesel.core.geom.bilinear
import kotlin.math.abs
import kotlin.math.floor

/** Bilinear image sampling and conversion to the normalised BGR CHW tensors used by Paddle. */
internal object OldPerfImageOps {

    private const val B_SCALE = 1.0f / (255.0f * 0.229f)
    private const val G_SCALE = 1.0f / (255.0f * 0.224f)
    private const val R_SCALE = 1.0f / (255.0f * 0.225f)
    private const val B_OFFSET = -0.485f / 0.229f
    private const val G_OFFSET = -0.456f / 0.224f
    private const val R_OFFSET = -0.406f / 0.225f
    private const val REC_SCALE = 1.0f / 127.5f
    /**
     * The fast path is taken only when the projective terms are exactly zero: the denominator is
     * then exactly 1.0, so dividing or not is the same double and the tensor is byte-identical
     * for every accepted input. A near-zero term is real (if tiny) projectivity and keeps the
     * projective path.
     */
    internal const val AFFINE_EPS = 0.0

    /** Resizes to BGR CHW and applies the detector normalisation. */
    fun resizeToBgrTensor(src: ArgbImage, dstW: Int, dstH: Int, out: FloatArray) {
        val plane = dstW * dstH
        require(out.size >= 3 * plane) { "output tensor is too small" }
        val srcW = src.width
        val srcH = src.height
        val srcPixels = src.pixels

        val x = Weights(srcW, dstW)
        val y = Weights(srcH, dstH)

        var o = 0
        for (row in 0 until dstH) {
            val row0 = y.low[row] * srcW
            val row1 = y.high[row] * srcW
            val fy = y.weight[row]
            for (col in 0 until dstW) {
                val p00 = srcPixels[row0 + x.low[col]]
                val p10 = srcPixels[row0 + x.high[col]]
                val p01 = srcPixels[row1 + x.low[col]]
                val p11 = srcPixels[row1 + x.high[col]]
                val fx = x.weight[col]
                out[o] = bilinear(p00, p10, p01, p11, 0, fx, fy) * B_SCALE + B_OFFSET
                out[plane + o] = bilinear(p00, p10, p01, p11, 8, fx, fy) * G_SCALE + G_OFFSET
                out[2 * plane + o] = bilinear(p00, p10, p01, p11, 16, fx, fy) * R_SCALE + R_OFFSET
                o++
            }
        }
    }

    /**
     * Homography mapping crop coordinates (0,0)-(width,height) to [quad]. The returned array is
     * [a, b, c, d, e, f, g, h] with sx = (a*x + b*y + c) / (g*x + h*y + 1), sy likewise.
     */
    fun homography(quad: Quad, width: Double, height: Double): DoubleArray {
        val out = DoubleArray(8)
        homography(quad, width, height, DoubleArray(72), out)
        return out
    }

    /**
     * [homography] writing into caller-owned scratch: [matrix] is the 8x9 linear system and
     * [out] the eight coefficients. Both are reused for every line instead of allocated per box.
     */
    internal fun homography(quad: Quad, width: Double, height: Double, matrix: DoubleArray, out: DoubleArray) {
        require(matrix.size >= 72) { "the linear system needs 8x9 doubles" }
        require(out.size >= 8) { "a homography has eight coefficients" }
        java.util.Arrays.fill(matrix, 0, 72, 0.0)
        for (k in 0 until 4) {
            // The four crop corners, inline: two DoubleArray(4) per line were the remaining
            // allocation in this hot path.
            val x = if (k == 1 || k == 2) width else 0.0
            val y = if (k == 2 || k == 3) height else 0.0
            val u = quad.xs[k].toDouble()
            val v = quad.ys[k].toDouble()
            val first = 2 * k * 9
            matrix[first] = x; matrix[first + 1] = y; matrix[first + 2] = 1.0
            matrix[first + 6] = -x * u; matrix[first + 7] = -y * u; matrix[first + 8] = u
            val second = (2 * k + 1) * 9
            matrix[second + 3] = x; matrix[second + 4] = y; matrix[second + 5] = 1.0
            matrix[second + 6] = -x * v; matrix[second + 7] = -y * v; matrix[second + 8] = v
        }
        for (column in 0 until 8) {
            var pivot = column
            for (row in column + 1 until 8) {
                if (abs(matrix[row * 9 + column]) > abs(matrix[pivot * 9 + column])) pivot = row
            }
            if (abs(matrix[pivot * 9 + column]) < 1e-12) {
                affineFallback(quad, width, height, out)
                return
            }
            if (pivot != column) {
                for (c in 0 until 9) {
                    val tmp = matrix[pivot * 9 + c]
                    matrix[pivot * 9 + c] = matrix[column * 9 + c]
                    matrix[column * 9 + c] = tmp
                }
            }
            val base = column * 9
            val divisor = matrix[base + column]
            for (c in column until 9) matrix[base + c] /= divisor
            for (row in 0 until 8) {
                if (row == column) continue
                val factor = matrix[row * 9 + column]
                if (factor == 0.0) continue
                val rowBase = row * 9
                for (c in column until 9) matrix[rowBase + c] -= factor * matrix[base + c]
            }
        }
        for (i in 0 until 8) out[i] = matrix[i * 9 + 8]
    }

    /**
     * Samples a quad into a normalised BGR CHW crop of [targetW] x [targetH]. [out] is filled
     * from its start; it must hold three planes of [targetH] x [targetW].
     *
     * Only an exactly affine transform maps crop coordinates without a division: its denominator
     * is exactly 1.0, so the fast path is byte-identical to the projective one. Most axis-aligned
     * screenshot text boxes solve this way; the branch is outside the pixel loop.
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
        val pixels = src.pixels
        val srcW = src.width
        val maxX = srcW - 1
        val maxY = src.height - 1
        if (transform[6] == 0.0 && transform[7] == 0.0) {
            for (ty in 0 until targetH) {
                val cy = (ty + 0.5) * scaleY - 0.5
                for (tx in 0 until targetW) {
                    val cx = (tx + 0.5) * scaleX - 0.5
                    val ox = if (rotated) cropW - 1.0 - cy else cx // np.rot90: crop (y, width - 1 - x)
                    val oy = if (rotated) cx else cy
                    sample(
                        pixels, srcW, maxX, maxY,
                        transform[0] * ox + transform[1] * oy + transform[2],
                        transform[3] * ox + transform[4] * oy + transform[5],
                        out, ty * targetW + tx, plane,
                    )
                }
            }
        } else {
            for (ty in 0 until targetH) {
                val cy = (ty + 0.5) * scaleY - 0.5
                for (tx in 0 until targetW) {
                    val cx = (tx + 0.5) * scaleX - 0.5
                    val ox = if (rotated) cropW - 1.0 - cy else cx // np.rot90: crop (y, width - 1 - x)
                    val oy = if (rotated) cx else cy
                    val denominator = transform[6] * ox + transform[7] * oy + 1.0
                    sample(
                        pixels, srcW, maxX, maxY,
                        (transform[0] * ox + transform[1] * oy + transform[2]) / denominator,
                        (transform[3] * ox + transform[4] * oy + transform[5]) / denominator,
                        out, ty * targetW + tx, plane,
                    )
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
        val fx = (sx - ix).toFloat(); val fy = (sy - iy).toFloat()
        val row0 = iy * srcW; val row1 = iy1 * srcW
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

    private fun affineFallback(quad: Quad, width: Double, height: Double, out: DoubleArray) {
        val ax = (quad.xs[1] - quad.xs[0]) / width
        val bx = (quad.xs[3] - quad.xs[0]) / height
        val ay = (quad.ys[1] - quad.ys[0]) / width
        val by = (quad.ys[3] - quad.ys[0]) / height
        out[0] = ax.toDouble()
        out[1] = bx.toDouble()
        out[2] = quad.xs[0].toDouble()
        out[3] = ay.toDouble()
        out[4] = by.toDouble()
        out[5] = quad.ys[0].toDouble()
        out[6] = 0.0
        out[7] = 0.0
    }
}
