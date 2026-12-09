package org.quesel.core.ocr

import kotlin.math.max

/** Row hashes of one frame, computed once and reused when it becomes the previous frame. */
internal class Rows(val height: Int, val exact: LongArray, val coarse: LongArray)

/**
 * Row hashing and offset matching for [LongShot]: consecutive frames of the same screen share a
 * vertical overlap, found from row hashes and a coarse colour signature. Internal to the
 * stitcher.
 */
internal object RowMatch {
    /** Fraction of the overlapping rows that must match exactly (or coarsely) to accept an offset. */
    private const val MIN_EXACT_RATIO = 0.7f
    private const val MIN_COARSE_RATIO = 0.55f

    fun match(a: Rows, b: Rows, top: Int = 0, bottom: Int = 0): LongShot.Match {
        val h = a.height
        // A blank page can have long runs of identical rows; keep the exclusions to a plausible
        // title bar and toolbar instead of treating the whole screen as fixed furniture.
        val cap = max(1, h / 3)
        val bar0 = top.coerceIn(0, cap)
        val bar1 = bottom.coerceIn(0, cap)
        val same = BooleanArray(h) { a.exact[it] == b.exact[it] }
        // Identical apart from the system bars: nothing new to append.
        if ((bar0 until h - bar1).all { same[it] }) return LongShot.Match(0, h, 0)
        var header = bar0
        while (header < h && same[header]) header++
        var footer = bar1
        while (footer < h - header && same[h - 1 - footer]) footer++
        header = header.coerceAtMost(max(cap, bar0))
        footer = footer.coerceAtMost(max(cap, bar1))
        val content = h - header - footer
        if (content < 32) return LongShot.Match(-1, header, footer)
        val minOverlap = max(16, content / 20)

        val exact = best(a, b, header, h - footer, minOverlap, exact = true)
        val first = exact?.takeIf { it.second >= MIN_EXACT_RATIO }
            ?: best(a, b, header, h - footer, minOverlap, exact = false)
                ?.takeIf { it.second >= MIN_COARSE_RATIO }
            ?: return LongShot.Match(-1, header, footer)
        return LongShot.Match(first.first, header, footer)
    }

    /**
     * The best candidate offset in [top] until [bottom] by matching row features: the returned
     * pair is (offset, fraction of overlapping rows that match).
     */
    private fun best(
        a: Rows,
        b: Rows,
        top: Int,
        bottom: Int,
        minOverlap: Int,
        exact: Boolean,
    ): Pair<Int, Float>? {
        val fa = if (exact) a.exact else a.coarse
        val fb = if (exact) b.exact else b.coarse
        var bestOffset = -1
        var bestScore = 0f
        var d = 1
        while (d <= bottom - top - minOverlap) {
            val overlap = bottom - top - d
            var matched = 0
            var y = top
            while (y < bottom - d) {
                if (fa[y + d] == fb[y]) matched++
                y++
            }
            val score = matched.toFloat() / overlap
            // Prefer the stronger match; on equal scores the larger overlap (smaller d) wins.
            if (score > bestScore) { bestScore = score; bestOffset = d }
            d++
        }
        return if (bestOffset < 0) null else bestOffset to bestScore
    }

    /** Exact row hashes and coarse row signatures, computed once per frame. */
    internal fun rows(img: ArgbImage): Rows {
        val w = img.width
        val h = img.height
        val px = img.pixels
        val exact = LongArray(h)
        val coarse = LongArray(h)
        for (y in 0 until h) {
            var hash = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
            var x = 0
            val row = y * w
            while (x < w) {
                hash = (hash xor (px[row + x].toLong() and 0xffffffffL)) * 0x100000001b3L
                x++
            }
            exact[y] = hash
            var sig = 0L
            var left = 0
            for (bucket in 0 until 16) {
                if (left >= w) { sig = sig shl 3; continue }
                val end = max(left + 1, w * (bucket + 1) / 16).coerceAtMost(w)
                var sum = 0
                for (k in left until end) sum += lum(px[row + k])
                val mean = sum / (end - left)
                sig = (sig shl 3) or (mean * 8L / 256).coerceIn(0, 7)
                left = end
            }
            coarse[y] = sig
        }
        return Rows(h, exact, coarse)
    }

    private fun lum(p: Int): Int =
        (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
}
