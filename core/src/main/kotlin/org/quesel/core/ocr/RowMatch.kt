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

    // The same thresholds as whole percents: best() prunes with integer cross multiplication to
    // keep the early exit exact (a float multiply could round a candidate out too early).
    private const val MIN_EXACT_PERCENT = 70
    private const val MIN_COARSE_PERCENT = 55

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
     * Every pair of equal rows votes for the offset between them, so all match counts are exact
     * in one pass when the frames are not too repetitive. A below-[minPercent] result returns
     * null (the caller discards it anyway), which the pruned fallback may also do. Exactly the
     * same accepted offset and score as [prunedBest].
     */
    internal fun best(
        a: Rows,
        b: Rows,
        top: Int,
        bottom: Int,
        minOverlap: Int,
        minPercent: Int,
        exact: Boolean,
    ): Pair<Int, Float>? {
        val length = bottom - top
        val maxOffset = length - minOverlap
        if (maxOffset >= 1 && length <= MAX_VOTE_ROWS) {
            val fa = if (exact) a.exact else a.coarse
            val fb = if (exact) b.exact else b.coarse
            val counts = vote(fa, fb, top, length, maxOffset)
            if (counts != null) {
                var bestOffset = -1
                var bestScore = 0f
                for (d in 1..maxOffset) {
                    val score = counts[d].toFloat() / (length - d)
                    if (score > bestScore) {
                        bestScore = score
                        bestOffset = d
                    }
                }
                return if (bestOffset < 0 || bestScore < minPercent / 100f) null else bestOffset to bestScore
            }
        }
        return prunedBest(a, b, top, bottom, minOverlap, minPercent, exact)
    }

    /**
     * Exact match counts per offset by voting: rows of b are indexed by their feature, and each
     * equal a/b pair votes for its offset. Null when the pair count is too high for the vote to
     * beat the pruned scan (many identical rows, e.g. blank margins); the caller then falls back,
     * so the result is never affected.
     */
    private fun vote(fa: LongArray, fb: LongArray, top: Int, length: Int, maxOffset: Int): IntArray? {
        val scratch = voteScratch.get()
        scratch.ensure(length, maxOffset)
        val mask = scratch.capacity - 1
        val heads = scratch.heads
        val keys = scratch.keys
        val sizes = scratch.sizes
        val next = scratch.next
        for (j in 0 until length) {
            val key = fb[top + j]
            var slot = mix(key) and mask
            while (heads[slot] >= 0 && keys[slot] != key) slot = (slot + 1) and mask
            if (heads[slot] < 0) {
                keys[slot] = key
                sizes[slot] = 0
            }
            next[j] = heads[slot]
            heads[slot] = j
            sizes[slot]++
        }
        var pairs = 0L
        for (i in 0 until length) {
            val slot = find(scratch, fa[top + i], mask)
            if (slot >= 0) {
                pairs += sizes[slot]
                if (pairs > MAX_VOTE_PAIRS) {
                    scratch.clear()
                    return null
                }
            }
        }
        val counts = scratch.counts
        java.util.Arrays.fill(counts, 0, maxOffset + 1, 0)
        for (i in 0 until length) {
            val slot = find(scratch, fa[top + i], mask)
            if (slot < 0) continue
            var position = heads[slot]
            while (position >= 0) {
                val d = i - position
                if (d in 1..maxOffset) counts[d]++
                position = next[position]
            }
        }
        scratch.clear()
        return counts
    }

    private fun find(scratch: VoteScratch, key: Long, mask: Int): Int {
        var slot = mix(key) and mask
        while (scratch.heads[slot] >= 0) {
            if (scratch.keys[slot] == key) return slot
            slot = (slot + 1) and mask
        }
        return -1
    }

    private fun mix(key: Long): Int = (key xor (key ushr 32)).toInt()

    /** One hash table per thread: the arrays are reused across frames instead of per call. */
    private class VoteScratch {
        var keys = LongArray(0)
        var heads = IntArray(0)
        var sizes = IntArray(0)
        var next = IntArray(0)
        var counts = IntArray(0)
        var capacity = 0

        /** Sizes the table for [rows] positions (load factor at most 2/3) and [offsets] candidates. */
        fun ensure(rows: Int, offsets: Int) {
            var wanted = 16
            val load = rows + (rows shr 1)
            while (wanted < load) wanted = wanted shl 1
            if (wanted > capacity) {
                capacity = wanted
                keys = LongArray(wanted)
                heads = IntArray(wanted) { -1 }
                sizes = IntArray(wanted)
            }
            if (next.size < rows) next = IntArray(rows)
            if (counts.size < offsets + 1) counts = IntArray(offsets + 1)
        }

        fun clear() {
            java.util.Arrays.fill(heads, 0, capacity, -1)
        }
    }

    private val voteScratch = ThreadLocal.withInitial { VoteScratch() }

    /** Taller frames would make the per-thread table retain more memory than the vote saves. */
    private const val MAX_VOTE_ROWS = 8192
    /** More equal-row pairs than this and the pruned scan is the cheaper path. */
    private const val MAX_VOTE_PAIRS = 1 shl 21

    /**
     * The pruned scan: a candidate is abandoned as soon as even matching every row left could
     * not beat the best score so far (a tie keeps the earlier, larger-overlap candidate) or
     * could not reach [minPercent]. The accepted offset and score are the same as without the
     * bound; a rejected below-ratio fallback may differ.
     */
    private fun prunedBest(
        a: Rows,
        b: Rows,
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
    internal fun rows(img: ArgbImage): Rows {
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
        return Rows(h, exact, coarse)
    }

    private fun lum(p: Int): Int =
        (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
}
