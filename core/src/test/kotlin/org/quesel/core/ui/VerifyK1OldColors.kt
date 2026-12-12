// Verbatim copy of core/src/main/kotlin/org/quesel/core/ui/TextColors.kt at 421d694, renamed.
package org.quesel.core.ui

import java.util.Random
import kotlin.math.PI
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
object K1OldTextColors {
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

/** Hand-built and seeded inputs for the TextColors differential test, not part of the old code. */
internal object K1ColorInputs {
    fun solid(width: Int, height: Int, colour: Int) = ArgbImage(width, height, IntArray(width * height) { colour })

    fun regions(width: Int, height: Int, colours: IntArray): ArgbImage {
        val px = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            px[y * width + x] = colours[(x.toLong() * colours.size / width).toInt().coerceAtMost(colours.size - 1)]
        }
        return ArgbImage(width, height, px)
    }

    fun noise(width: Int, height: Int, seed: Long, palette: IntArray): ArgbImage {
        val px = IntArray(width * height)
        var state = seed or 1L
        for (i in px.indices) {
            state = state * 6364136223846793005L + 1442695040888963407L
            px[i] = palette[((state ushr 33).toInt() and 0x7fffffff) % palette.size]
        }
        return ArgbImage(width, height, px)
    }

    fun blend(a: Int, b: Int): Int {
        fun channel(shift: Int) = (((a shr shift) and 0xff) + ((b shr shift) and 0xff)) / 2
        return (0xff shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /** The old TextColorsTest's page: [ink] strokes 2 px wide every 8 px over [page] or [button]. */
    fun stroked(page: Int, button: Int?, ink: Int): Pair<ArgbImage, TurnedBox> {
        val w = 200
        val h = 60
        val px = IntArray(w * h) { page }
        val left = 40
        val top = 20
        val right = 160
        val bottom = 40
        for (y in top until bottom) for (x in left until right) {
            val ground = button ?: page
            px[y * w + x] = when ((x - left) % 8) {
                0, 1 -> ink
                2 -> blend(ink, ground)
                else -> ground
            }
        }
        return ArgbImage(w, h, px) to TurnedBox((left + right) / 2f, (top + bottom) / 2f, (right - left).toFloat(), (bottom - top).toFloat(), 0f)
    }

    fun randomColour(r: Random): Int = when (r.nextInt(6)) {
        0 -> (0xff shl 24) or r.nextInt(0x1000000)
        1 -> {
            val grey = r.nextInt(256)
            (0xff shl 24) or (grey shl 16) or (grey shl 8) or grey
        }
        2 -> 0xFF000000.toInt()
        3 -> 0xFFFFFFFF.toInt()
        4 -> (r.nextInt() and 0x00FFFFFF) or (r.nextInt(256) shl 24)
        else -> r.nextInt()
    }

    fun randomImage(r: Random, w: Int, h: Int): ArgbImage {
        val colours = IntArray(1 + r.nextInt(4)) { randomColour(r) }
        val px = IntArray(w * h)
        when (r.nextInt(6)) {
            0 -> java.util.Arrays.fill(px, colours[0])
            1 -> for (y in 0 until h) {
                val colour = colours[((y.toLong() * colours.size) / h).toInt().coerceAtMost(colours.size - 1)]
                java.util.Arrays.fill(px, y * w, y * w + w, colour)
            }
            2 -> {
                val cell = 1 + r.nextInt(16)
                for (y in 0 until h) for (x in 0 until w) px[y * w + x] = colours[((x / cell) + (y / cell)) % colours.size]
            }
            3 -> {
                var state = r.nextLong() or 1L
                for (i in px.indices) {
                    state = state * 6364136223846793005L + 1442695040888963407L
                    px[i] = colours[((state ushr 33).toInt() and 0x7fffffff) % colours.size]
                }
            }
            4 -> {
                val ink = colours[1 % colours.size]
                java.util.Arrays.fill(px, colours[0])
                val step = 4 + r.nextInt(12)
                for (y in h / 4 until h * 3 / 4) for (x in 0 until w) if (x % step < 2) px[y * w + x] = ink
            }
            else -> {
                var state = r.nextLong() or 1L
                for (i in px.indices) {
                    state = state * 6364136223846793005L + 1442695040888963407L
                    px[i] = (0xff shl 24) or ((state ushr 40).toInt() and 0xffffff)
                }
            }
        }
        return ArgbImage(w, h, px)
    }

    fun randomBox(r: Random, w: Int, h: Int): TurnedBox {
        val cx = (r.nextFloat() * 1.6f - 0.3f) * w
        val cy = (r.nextFloat() * 1.6f - 0.3f) * h
        val bw = when (r.nextInt(10)) {
            0 -> 0f
            1 -> r.nextFloat() * 4f
            2 -> -r.nextFloat() * w
            else -> r.nextFloat() * 1.6f * w
        }
        val bh = when (r.nextInt(10)) {
            0 -> 0f
            1 -> r.nextFloat() * 4f
            2 -> -r.nextFloat() * h
            else -> r.nextFloat() * 1.6f * h
        }
        val angle = when (r.nextInt(8)) {
            0 -> 0f
            1 -> (PI / 2).toFloat()
            2 -> (r.nextFloat() * 2f - 1f) * 100f
            else -> r.nextFloat() * 6.2831855f - 3.1415927f
        }
        return TurnedBox(cx, cy, bw, bh, angle)
    }

    fun randomList(r: Random, size: Int, distinct: Int): List<Int> {
        if (size == 0) return emptyList()
        val palette = IntArray(distinct) { randomColour(r) }
        return List(size) { palette[r.nextInt(palette.size)] }
    }
}
