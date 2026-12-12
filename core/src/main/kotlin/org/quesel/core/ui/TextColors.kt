package org.quesel.core.ui

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.quesel.core.geom.TurnedBox
import org.quesel.core.ocr.ArgbImage

/**
 * The colours a translation is drawn in over a text block: its background and its ink, read from
 * the screenshot so the cover blends in and coloured text (a link, a red warning, white on a
 * button) keeps its colour.
 *
 * The block's pixels fall into two groups, background and ink, found with two-means seeded by
 * the colour just outside the block. The larger group is the background, since letters cover
 * less of a block than the space around them. The ink is the half of the other group farthest
 * from the background, so the anti-aliased letter edges do not fade it. Ink without enough
 * contrast on the background (a block that is all one colour, a faint watermark) gives way to
 * near-black or near-white.
 */
object TextColors {
    /** Packed opaque ARGB colours. */
    class Colors(val background: Int, val ink: Int)

    /** Readable text needs this WCAG contrast ratio; screen text at overlay sizes is large text. */
    private const val MIN_CONTRAST = 3.0
    // Literal fallbacks: the ink is drawn over a screenshot's colours, not over a theme surface.
    private const val DARK = 0xFF141414.toInt()
    private const val LIGHT = 0xFFF5F5F5.toInt()
    private const val MAX_SAMPLES = 4096
    /** The outline samples: 25 columns above and below plus 9 rows left and right, two each. */
    private const val RING_SAMPLES = 68
    /** RGB distance between inks of one paragraph's lines stays well under this. */
    private const val SAME_INK = 40.0

    /**
     * The sRGB linearisation of every 8-bit channel value. Each entry is computed with exactly
     * the formula [luminance] used per channel, so the contrast decisions stay bit-identical.
     */
    private val LINEAR = DoubleArray(256) { value ->
        val c = value / 255.0
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun of(img: ArgbImage, box: TurnedBox): Colors {
        val c = cos(box.angle); val s = sin(box.angle)
        fun at(u: Float, v: Float): Int {
            val x = (box.cx + u * c - v * s).toInt().coerceIn(0, img.width - 1)
            val y = (box.cy + u * s + v * c).toInt().coerceIn(0, img.height - 1)
            return img.pixels[y * img.width + x]
        }
        val hw = box.width / 2; val hh = box.height / 2
        val ring = IntArray(RING_SAMPLES)
        var ringCount = 0
        for (k in 0..24) { val u = -hw - 2 + (2 * hw + 4) * k / 24; ring[ringCount++] = at(u, -hh - 2); ring[ringCount++] = at(u, hh + 2) }
        for (k in 0..8) { val v = -hh - 2 + (2 * hh + 4) * k / 8; ring[ringCount++] = at(-hw - 2, v); ring[ringCount++] = at(hw + 2, v) }
        // A grid over the block, fine enough to land on strokes a few pixels wide. Two spare
        // columns and rows cover the float step's rounding at the edges.
        val step = max(1f, sqrt(box.width * box.height / MAX_SAMPLES))
        val columns = (box.width / step).toInt().coerceAtLeast(1) + 2
        val rows = (box.height / step).toInt().coerceAtLeast(1) + 2
        val inside = IntArray(columns * rows)
        var insideCount = 0
        var v = -hh + step / 2
        while (v < hh) {
            var u = -hw + step / 2
            while (u < hw) { inside[insideCount++] = at(u, v); u += step }
            v += step
        }
        return split(ring, ringCount, inside, insideCount)
    }

    /** The background and ink of a block from the pixels just outside it ([ring]) and inside it. */
    fun split(ring: List<Int>, inside: List<Int>): Colors =
        split(ring.toIntArray(), ring.size, inside.toIntArray(), inside.size)

    private fun split(ring: IntArray, ringCount: Int, inside: IntArray, insideCount: Int): Colors {
        val outside = commonest(ring, ringCount)
        if (insideCount == 0) return Colors(outside, readableOn(outside))
        var ar = channel(outside, 16); var ag = channel(outside, 8); var ab = channel(outside)
        // The farthest pixel of the block from the outline seeds the second mean.
        var br = 0.0; var bg = 0.0; var bb = 0.0
        var farthest = -1.0
        for (i in 0 until insideCount) {
            val color = inside[i]
            val r = channel(color, 16); val g = channel(color, 8); val b = channel(color)
            val distance = squared(r - ar) + squared(g - ag) + squared(b - ab)
            if (distance > farthest) { farthest = distance; br = r; bg = g; bb = b }
        }
        // Scalar accumulators, not a DoubleArray per pixel per iteration.
        val group = BooleanArray(insideCount)
        repeat(8) {
            var sar = 0.0; var sag = 0.0; var sab = 0.0; var na = 0
            var sbr = 0.0; var sbg = 0.0; var sbb = 0.0; var nb = 0
            for (i in 0 until insideCount) {
                val color = inside[i]
                val r = channel(color, 16); val g = channel(color, 8); val b = channel(color)
                val inB = squared(r - br) + squared(g - bg) + squared(b - bb) <
                    squared(r - ar) + squared(g - ag) + squared(b - ab)
                group[i] = inB
                if (inB) { sbr += r; sbg += g; sbb += b; nb++ } else { sar += r; sag += g; sab += b; na++ }
            }
            if (na > 0) { ar = sar / na; ag = sag / na; ab = sab / na }
            if (nb > 0) { br = sbr / nb; bg = sbg / nb; bb = sbb / nb }
        }
        var inB = 0
        for (i in 0 until insideCount) if (group[i]) inB++
        val bgGroup = inB > insideCount - inB
        // Medians, not means: the anti-aliased pixels between ink and background sit in both
        // groups' tails and would pull a mean towards the other colour.
        val bgRed = IntArray(insideCount); val bgGreen = IntArray(insideCount); val bgBlue = IntArray(insideCount)
        var bgCount = 0
        for (i in 0 until insideCount) {
            if (group[i] == bgGroup) {
                val color = inside[i]
                bgRed[bgCount] = (color shr 16) and 0xff
                bgGreen[bgCount] = (color shr 8) and 0xff
                bgBlue[bgCount] = color and 0xff
                bgCount++
            }
        }
        val background = pack(median(bgRed, bgCount), median(bgGreen, bgCount), median(bgBlue, bgCount))
        val inkCount = insideCount - bgCount
        if (inkCount == 0) return Colors(background, readableOn(background))
        // The ink group's farthest half decides the ink, so the anti-aliased edge does not.
        val inkColors = IntArray(inkCount)
        val inkDistances = DoubleArray(inkCount)
        val bgr = channel(background, 16); val bgg = channel(background, 8); val bgb = channel(background)
        var inkAt = 0
        for (i in 0 until insideCount) {
            if (group[i] != bgGroup) {
                val color = inside[i]
                val r = channel(color, 16); val g = channel(color, 8); val b = channel(color)
                inkColors[inkAt] = color
                inkDistances[inkAt] = squared(r - bgr) + squared(g - bgg) + squared(b - bgb)
                inkAt++
            }
        }
        sortDescending(inkDistances, inkColors, inkCount)
        val take = max(1, inkCount / 2)
        val inkRed = IntArray(take); val inkGreen = IntArray(take); val inkBlue = IntArray(take)
        for (i in 0 until take) {
            val color = inkColors[i]
            inkRed[i] = (color shr 16) and 0xff
            inkGreen[i] = (color shr 8) and 0xff
            inkBlue[i] = color and 0xff
        }
        val inkColor = pack(median(inkRed, take), median(inkGreen, take), median(inkBlue, take))
        return Colors(background, if (contrast(inkColor, background) >= MIN_CONTRAST) inkColor else readableOn(background))
    }

    /** The per-channel median of the first [count] values: the same primitive sort, upper median. */
    private fun median(values: IntArray, count: Int): Int {
        val sorted = values.copyOf(count)
        sorted.sort()
        return sorted[count / 2]
    }

    /** Stable descending sort, so equal distances keep their encounter order as `sortedByDescending` did. */
    private fun sortDescending(keys: DoubleArray, values: IntArray, count: Int) {
        if (count < 2) return
        val tempKeys = DoubleArray(count)
        val tempValues = IntArray(count)
        mergeSort(keys, values, tempKeys, tempValues, 0, count)
    }

    private fun mergeSort(
        keys: DoubleArray,
        values: IntArray,
        tempKeys: DoubleArray,
        tempValues: IntArray,
        from: Int,
        to: Int,
    ) {
        if (to - from < 2) return
        val middle = (from + to) ushr 1
        mergeSort(keys, values, tempKeys, tempValues, from, middle)
        mergeSort(keys, values, tempKeys, tempValues, middle, to)
        var left = from; var right = middle; var output = from
        while (left < middle && right < to) {
            // Left wins ties: the input order was ascending pixel index.
            if (keys[left] >= keys[right]) {
                tempKeys[output] = keys[left]; tempValues[output] = values[left]; left++
            } else {
                tempKeys[output] = keys[right]; tempValues[output] = values[right]; right++
            }
            output++
        }
        while (left < middle) { tempKeys[output] = keys[left]; tempValues[output] = values[left]; left++; output++ }
        while (right < to) { tempKeys[output] = keys[right]; tempValues[output] = values[right]; right++; output++ }
        System.arraycopy(tempKeys, from, keys, from, to - from)
        System.arraycopy(tempValues, from, values, from, to - from)
    }

    /**
     * Whether two inks are the same colour to a reader: lines of one paragraph differ by noise,
     * a link or a heading set in another grey by much more.
     */
    fun sameInk(x: Int, y: Int) = dist(rgb(x), rgb(y)) < SAME_INK * SAME_INK

    /** Near-black or near-white, whichever reads better on [background]. */
    fun readableOn(background: Int) = if (contrast(DARK, background) >= contrast(LIGHT, background)) DARK else LIGHT

    /** The WCAG contrast ratio of two colours, 1 to 21. */
    fun contrast(x: Int, y: Int): Double {
        val lx = luminance(x); val ly = luminance(y)
        return (max(lx, ly) + 0.05) / (min(lx, ly) + 0.05)
    }

    private fun luminance(color: Int): Double =
        0.2126 * LINEAR[(color shr 16) and 0xff] +
            0.7152 * LINEAR[(color shr 8) and 0xff] +
            0.0722 * LINEAR[color and 0xff]

    /** The colour most of the first [count] [pixels] share, to a 5-bit-per-channel bucket, as the mean of that bucket. */
    private fun commonest(pixels: IntArray, count: Int): Int {
        require(count > 0) { "a block needs at least one outline pixel" }
        // No groupBy maps: buckets are small and tie order must stay the first-seen bucket.
        var topBucket = 0
        var topCount = 0
        for (i in 0 until count) {
            val bucket = bucketOf(pixels[i])
            var seen = 0
            for (j in 0 until count) if (bucketOf(pixels[j]) == bucket) seen++
            if (seen > topCount) { topCount = seen; topBucket = bucket }
        }
        var red = 0.0; var green = 0.0; var blue = 0.0
        for (i in 0 until count) {
            val color = pixels[i]
            if (bucketOf(color) == topBucket) {
                red += channel(color, 16); green += channel(color, 8); blue += channel(color)
            }
        }
        return pack((red / topCount).toInt(), (green / topCount).toInt(), (blue / topCount).toInt())
    }

    private fun bucketOf(color: Int) =
        ((color shr 19) and 0x1f shl 10) or ((color shr 11) and 0x1f shl 5) or ((color shr 3) and 0x1f)

    private fun channel(color: Int, shift: Int = 0) = ((color shr shift) and 0xff).toDouble()

    private fun squared(value: Double) = value * value

    private fun rgb(color: Int) = doubleArrayOf(channel(color, 16), channel(color, 8), channel(color))

    private fun dist(p: DoubleArray, q: DoubleArray) =
        squared(p[0] - q[0]) + squared(p[1] - q[1]) + squared(p[2] - q[2])

    private fun pack(red: Int, green: Int, blue: Int): Int =
        (0xff shl 24) or (red.coerceIn(0, 255) shl 16) or (green.coerceIn(0, 255) shl 8) or blue.coerceIn(0, 255)
}
