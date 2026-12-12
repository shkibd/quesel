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
object OldTextColors {
    // Verbatim copy of TextColors from 421d694, renamed for the old-vs-new equivalence test.
    /** Packed opaque ARGB colours. */
    class Colors(val background: Int, val ink: Int)

    /** Readable text needs this WCAG contrast ratio; screen text at overlay sizes is large text. */
    private const val MIN_CONTRAST = 3.0
    // Literal fallbacks: the ink is drawn over a screenshot's colours, not over a theme surface.
    private const val DARK = 0xFF141414.toInt()
    private const val LIGHT = 0xFFF5F5F5.toInt()
    private const val MAX_SAMPLES = 4096
    /** RGB distance between inks of one paragraph's lines stays well under this. */
    private const val SAME_INK = 40.0

    fun of(img: ArgbImage, box: TurnedBox): Colors {
        val c = cos(box.angle); val s = sin(box.angle)
        fun at(u: Float, v: Float): Int {
            val x = (box.cx + u * c - v * s).toInt().coerceIn(0, img.width - 1)
            val y = (box.cy + u * s + v * c).toInt().coerceIn(0, img.height - 1)
            return img.pixels[y * img.width + x]
        }
        val hw = box.width / 2; val hh = box.height / 2
        val ring = ArrayList<Int>()
        for (k in 0..24) { val u = -hw - 2 + (2 * hw + 4) * k / 24; ring += at(u, -hh - 2); ring += at(u, hh + 2) }
        for (k in 0..8) { val v = -hh - 2 + (2 * hh + 4) * k / 8; ring += at(-hw - 2, v); ring += at(hw + 2, v) }
        // A grid over the block, fine enough to land on strokes a few pixels wide.
        val step = max(1f, sqrt(box.width * box.height / MAX_SAMPLES))
        val inside = ArrayList<Int>()
        var v = -hh + step / 2
        while (v < hh) {
            var u = -hw + step / 2
            while (u < hw) { inside += at(u, v); u += step }
            v += step
        }
        return split(ring, inside)
    }

    /** The background and ink of a block from the pixels just outside it ([ring]) and inside it. */
    fun split(ring: List<Int>, inside: List<Int>): Colors {
        val outside = commonest(ring)
        if (inside.isEmpty()) return Colors(outside, readableOn(outside))
        var a = rgb(outside)
        var b = rgb(inside.maxBy { dist(rgb(it), a) })
        val group = BooleanArray(inside.size)
        repeat(8) {
            val sa = DoubleArray(3); val sb = DoubleArray(3); var na = 0; var nb = 0
            for (i in inside.indices) {
                val p = rgb(inside[i])
                group[i] = dist(p, b) < dist(p, a)
                val sum = if (group[i]) sb.also { nb++ } else sa.also { na++ }
                for (k in 0..2) sum[k] += p[k]
            }
            if (na > 0) a = DoubleArray(3) { sa[it] / na }
            if (nb > 0) b = DoubleArray(3) { sb[it] / nb }
        }
        val inB = group.count { it }
        val bgGroup = inB > inside.size - inB
        // Medians, not means: the anti-aliased pixels between ink and background sit in both
        // groups' tails and would pull a mean towards the other colour.
        val background = median(inside.indices.filter { group[it] == bgGroup }.map { rgb(inside[it]) })
        val bg = rgb(background)
        val ink = inside.indices.filter { group[it] != bgGroup }.map { rgb(inside[it]) }
            .sortedByDescending { dist(it, bg) }.let { it.take(max(1, it.size / 2)) }
        if (ink.isEmpty()) return Colors(background, readableOn(background))
        val inkColor = median(ink)
        return Colors(background, if (contrast(inkColor, background) >= MIN_CONTRAST) inkColor else readableOn(background))
    }

    /** The per-channel median of [pixels]. */
    private fun median(pixels: List<DoubleArray>): Int =
        pack(DoubleArray(3) { k -> pixels.map { it[k] }.sorted()[pixels.size / 2] })

    /** The colour most of [pixels] share, to a 5-bit-per-channel bucket, as the mean of that bucket. */
    private fun commonest(pixels: List<Int>): Int {
        val buckets = pixels.groupBy { ((it shr 19) and 0x1f shl 10) or ((it shr 11) and 0x1f shl 5) or ((it shr 3) and 0x1f) }
        val top = buckets.values.maxBy { it.size }
        return pack(DoubleArray(3) { k -> top.sumOf { rgb(it)[k] } / top.size })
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

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((color shr shift) and 0xff) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun rgb(color: Int) = doubleArrayOf(((color shr 16) and 0xff).toDouble(), ((color shr 8) and 0xff).toDouble(), (color and 0xff).toDouble())

    private fun dist(p: DoubleArray, q: DoubleArray) = (p[0] - q[0]).pow(2) + (p[1] - q[1]).pow(2) + (p[2] - q[2]).pow(2)

    private fun pack(p: DoubleArray): Int =
        (0xff shl 24) or (p[0].toInt().coerceIn(0, 255) shl 16) or (p[1].toInt().coerceIn(0, 255) shl 8) or p[2].toInt().coerceIn(0, 255)
}
