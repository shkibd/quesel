package org.quesel.core.verify.k2
import org.quesel.core.ocr.*

import kotlin.math.max

/** Row hashes of one frame, computed once and reused when it becomes the previous frame. */
internal class V2OldRows(val height: Int, val exact: LongArray, val coarse: LongArray)

/**
 * Row hashing and offset matching for [LongShot]: consecutive frames of the same screen share a
 * vertical overlap, found from row hashes and a coarse colour signature. Internal to the
 * stitcher.
 */
internal object V2OldRowMatch {
    /** Fraction of the overlapping rows that must match exactly (or coarsely) to accept an offset. */
    private const val MIN_EXACT_RATIO = 0.7f
    private const val MIN_COARSE_RATIO = 0.55f

    // The same thresholds as whole percents: best() prunes with integer cross multiplication to
    // keep the early exit exact (a float multiply could round a candidate out too early).
    private const val MIN_EXACT_PERCENT = 70
    private const val MIN_COARSE_PERCENT = 55

    fun match(a: V2OldRows, b: V2OldRows, top: Int = 0, bottom: Int = 0): LongShot.Match {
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

        val exact = best(a, b, header, h - footer, minOverlap, MIN_EXACT_PERCENT, exact = true)
        val first = exact?.takeIf { it.second >= MIN_EXACT_RATIO }
            ?: best(a, b, header, h - footer, minOverlap, MIN_COARSE_PERCENT, exact = false)
                ?.takeIf { it.second >= MIN_COARSE_RATIO }
            ?: return LongShot.Match(-1, header, footer)
        return LongShot.Match(first.first, header, footer)
    }

    /**
     * The best candidate offset in [top] until [bottom] by matching row features: the returned
     * pair is (offset, fraction of overlapping rows that match).
     *
     * A candidate is abandoned as soon as even matching every row left could not beat the best
     * score so far (a tie keeps the earlier, larger-overlap candidate) or could not reach
     * [minPercent], which the caller requires anyway. The accepted offset and score are therefore
     * the same as without the bound; a rejected below-ratio fallback may be returned earlier.
     * Comparisons use cross multiplication: the old float multiply could round a candidate out.
     */
    internal fun best(
        a: V2OldRows,
        b: V2OldRows,
        top: Int,
        bottom: Int,
        minOverlap: Int,
        minPercent: Int,
        exact: Boolean,
    ): Pair<Int, Float>? {
        val fa = if (exact) a.exact else a.coarse
        val fb = if (exact) b.exact else b.coarse
        var bestOffset = -1
        var bestScore = 0f
        var bestMatched = 0
        // 0 would make every score a tie with "no best yet"; a candidate needs matched > 0.
        var bestOverlap = 1
        var d = 1
        while (d <= bottom - top - minOverlap) {
            val overlap = bottom - top - d
            var matched = 0
            var abandoned = false
            var y = top
            while (y < bottom - d) {
                if (fa[y + d] == fb[y]) matched++
                y++
                val reach = matched + (bottom - d - y) // rows still comparable, if all matched
                if (reach.toLong() * bestOverlap <= bestMatched.toLong() * overlap ||
                    reach.toLong() * 100 < overlap.toLong() * minPercent
                ) {
                    abandoned = true
                    break
                }
            }
            if (!abandoned) {
                val score = matched.toFloat() / overlap
                // Prefer the stronger match; on equal scores the larger overlap (smaller d) wins.
                if (score > bestScore) {
                    bestScore = score
                    bestOffset = d
                    bestMatched = matched
                    bestOverlap = overlap
                }
            }
            d++
        }
        return if (bestOffset < 0) null else bestOffset to bestScore
    }

    /**
     * Exact row hashes and coarse row signatures, computed once per frame.
     *
     * One pixel pass feeds both features. The luminance formula stays the old /1000 one: the
     * 77/150/29 fixed-point approximation changes a bucket signature on real frames (the test
     * compares both row arrays against the old implementation), and the fused pass already saves
     * the second read of the row.
     */
    internal fun rows(img: ArgbImage): V2OldRows {
        val w = img.width
        val h = img.height
        val px = img.pixels
        val exact = LongArray(h)
        val coarse = LongArray(h)
        for (y in 0 until h) {
            var hash = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
            var sig = 0L
            var bucket = 0
            var left = 0
            // End of the current bucket: the old loop's max(left + 1, w * (bucket + 1) / 16),
            // clamped to the row; buckets past a short row only shift the signature.
            var end = max(left + 1, w / 16).coerceAtMost(w)
            var sum = 0
            var x = 0
            val row = y * w
            while (x < w) {
                val p = px[row + x]
                hash = (hash xor (p.toLong() and 0xffffffffL)) * 0x100000001b3L
                sum += lum(p)
                x++
                if (x == end) {
                    val mean = sum / (x - left)
                    sig = (sig shl 3) or (mean * 8L / 256).coerceIn(0, 7)
                    bucket++
                    left = x
                    sum = 0
                    if (bucket < 16) {
                        end = max(left + 1, w * (bucket + 1) / 16).coerceAtMost(w)
                    }
                }
            }
            // A row narrower than 16 pixels did not start every bucket; the old loop shifted the
            // signature once per missing bucket.
            if (bucket < 16) sig = sig shl (3 * (16 - bucket))
            exact[y] = hash
            coarse[y] = sig
        }
        return V2OldRows(h, exact, coarse)
    }

    private fun lum(p: Int): Int =
        (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
}
