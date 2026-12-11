package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage
import kotlin.math.abs
import kotlin.math.max

/**
 * The sampled luminance gradient passes of [RegionFinder]. They live in their own file so
 * [RegionFinder] stays inside the gate line budget; every expression is unchanged from 7b16e4b
 * and the equivalence tests compare the resulting boxes bit for bit.
 */
internal object RegionGradients {

    /**
     * Fills [profile] with the vertical edge strength of every x and [fraction] with the share of
     * sampled rows where it is an edge, then returns the largest strength before normalisation.
     * Each source luminance feeds two neighbouring x samples, so it is computed once per row.
     */
    fun vertical(
        img: ArgbImage,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        rowStep: Int,
        profile: FloatArray,
        fraction: FloatArray,
    ): Float {
        var rows = 0
        var y = 2
        while (y < rh - 2) {
            var previous = lum(img, x0 + 1, y0 + y)
            var current = lum(img, x0 + 2, y0 + y)
            for (x in 2 until rw - 2) {
                val next = lum(img, x0 + x + 1, y0 + y)
                val g = abs(next - previous)
                profile[x] += g
                if (g > EDGE) fraction[x] += 1f
                previous = current
                current = next
            }
            rows++
            y += rowStep
        }
        var maximum = 0f
        for (x in 2 until rw - 2) {
            if (rows > 0) {
                profile[x] /= rows
                fraction[x] /= rows
                maximum = max(maximum, profile[x])
            }
        }
        return maximum
    }

    /**
     * Fills [profile] with the horizontal edge strength of every y and [fraction] with the share
     * of sampled x where it is an edge, then returns the largest strength before normalisation.
     * Each sampled row luminance is computed once into a three-row ring and reused.
     */
    fun horizontal(
        img: ArgbImage,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        colStep: Int,
        profile: FloatArray,
        fraction: FloatArray,
    ): Float {
        var maximum = 0f
        val sampleCount = if (rw > 4) (rw - 4 + colStep - 1) / colStep else 0
        val sampleXs = IntArray(sampleCount) { 2 + it * colStep }
        val rowLum = Array(3) { FloatArray(sampleCount) }
        fun fillRow(row: Int) {
            val into = rowLum[row % 3]
            val py = y0 + row
            for (i in 0 until sampleCount) {
                into[i] = lum(img, x0 + sampleXs[i], py)
            }
        }
        for (row in 1..3) {
            if (row <= rh - 2) fillRow(row)
        }
        for (y in 2 until rh - 2) {
            val up = rowLum[(y - 1) % 3]
            val down = rowLum[(y + 1) % 3]
            var sum = 0f
            var n = 0
            var strong = 0
            for (i in 0 until sampleCount) {
                val g = abs(down[i] - up[i])
                sum += g
                n++
                if (g > EDGE) strong++
            }
            if (n > 0) {
                profile[y] = sum / n
                fraction[y] = strong.toFloat() / n
                maximum = max(maximum, profile[y])
            }
            if (y + 2 <= rh - 2) fillRow(y + 2)
        }
        return maximum
    }

    private fun lum(img: ArgbImage, x: Int, y: Int): Float {
        val p = img.pixels[y * img.width + x]
        return ((p ushr 16 and 0xFF) * 0.299f + (p ushr 8 and 0xFF) * 0.587f + (p and 0xFF) * 0.114f)
    }

    private const val EDGE = 14f
}
