package org.quesel.core.ocr

import kotlin.math.max

/**
 * Stitching for scrolling screenshots. Two consecutive frames of the same screen contain a
 * vertical overlap: the content of the lower frame starts partway down the upper one, while the
 * app's fixed header and footer stay at the same screen position and repeat in both frames.
 *
 * [match] finds that offset from the pixels alone. Rows are compared by hash for speed; a coarse
 * row signature (the mean colour of sixteen horizontal slices) is used as a fallback when the
 * app redraws the scrolled content slightly differently.
 *
 * [Stitcher] is the streaming form used by the app (frames arrive one at a time and only the
 * previous frame and the growing output are kept); [stitch] is the batch form over the same code.
 */
object LongShot {
    /**
     * How two consecutive frames relate: [offset] is how far the content moved up between them
     * (0: the frames are identical; -1: no overlap was found), [header] and [footer] are the
     * fixed screen rows at the top and bottom that were left out of the comparison.
     */
    class Match(val offset: Int, val header: Int, val footer: Int)

    /** Row hashes of one frame, computed once and reused when it becomes the previous frame. */
    internal class Rows(val height: Int, val exact: LongArray, val coarse: LongArray)

    /** Fraction of the overlapping rows that must match exactly (or coarsely) to accept an offset. */
    private const val MIN_EXACT_RATIO = 0.7f
    private const val MIN_COARSE_RATIO = 0.55f

    /**
     * Frame rows 0..[Match.header] and [height]-[Match.footer]..[height] are fixed: excluded from
     * matching. [top] and [bottom] rows are fixed whatever they show (the status and navigation
     * bars, whose clock or icons can change between frames); the fixed bands grow from there over
     * the rows that are the same in both frames (a pinned toolbar).
     */
    fun match(prev: ArgbImage, next: ArgbImage, top: Int = 0, bottom: Int = 0): Match {
        require(prev.width == next.width && prev.height == next.height) { "frames must have the same size" }
        return match(rows(prev), rows(next), top, bottom)
    }

    internal fun match(a: Rows, b: Rows, top: Int = 0, bottom: Int = 0): Match {
        val h = a.height
        // A blank page can have long runs of identical rows; keep the exclusions to a plausible
        // title bar and toolbar instead of treating the whole screen as fixed furniture.
        val cap = max(1, h / 3)
        val bar0 = top.coerceIn(0, cap)
        val bar1 = bottom.coerceIn(0, cap)
        val same = BooleanArray(h) { a.exact[it] == b.exact[it] }
        // Identical apart from the system bars: nothing new to append.
        if ((bar0 until h - bar1).all { same[it] }) return Match(0, h, 0)
        var header = bar0
        while (header < h && same[header]) header++
        var footer = bar1
        while (footer < h - header && same[h - 1 - footer]) footer++
        header = header.coerceAtMost(max(cap, bar0))
        footer = footer.coerceAtMost(max(cap, bar1))
        val content = h - header - footer
        if (content < 32) return Match(-1, header, footer)
        val minOverlap = max(16, content / 20)

        val exact = best(a, b, header, h - footer, minOverlap, exact = true)
        val first = exact?.takeIf { it.second >= MIN_EXACT_RATIO }
            ?: best(a, b, header, h - footer, minOverlap, exact = false)
                ?.takeIf { it.second >= MIN_COARSE_RATIO }
            ?: return Match(-1, header, footer)
        return Match(first.first, header, footer)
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

    /**
     * Streaming stitcher: add frames in capture order. It keeps the previous frame's row hashes
     * (so each frame is hashed once), the first frame until the first overlap is known, and the
     * growing output pixels, capped at [maxPixels] to protect the app's heap.
     *
     * [upward] is for frames taken while scrolling towards the top of a page: the content moves
     * down between frames and new rows appear at the top. Such a sequence is the downward case
     * upside down, so every frame is read with its rows reversed, the same matching and appending
     * run unchanged, and the output's rows are reversed once at the end. With [jumps] false, a
     * frame that shares no rows with the previous one (a dialog, a refresh, another screen) is
     * left out and reported with offset -1, instead of being appended as a new page.
     */
    class Stitcher(
        private val maxPixels: Int = DEFAULT_MAX_PIXELS,
        private val upward: Boolean = false,
        private val jumps: Boolean = true,
        /** Screen rows always fixed at the top and bottom (system bars); see [match]. */
        top: Int = 0,
        bottom: Int = 0,
    ) {
        // In reading order: an upward stitch reads every frame bottom row first.
        private val barFirst = if (upward) bottom else top
        private val barLast = if (upward) top else bottom
        /** What one [add] did: [offset] as in [Match], [added] rows appended, [done] when capped. */
        class Step(val offset: Int, val added: Int, val first: Boolean, val done: Boolean)

        private var width = 0
        private var height = 0
        private var first: ArgbImage? = null
        private var prev: ArgbImage? = null
        private var prevRows: Rows? = null
        private var out: IntArray? = null
        private var outHeight = 0
        private var footer = 0
        private var frames = 0
        private var last: ArgbImage? = null
        private var stitched: ArgbImage? = null

        val frameCount: Int get() = frames
        val outputHeight: Int get() = outHeight

        private val maxHeight: Int get() = if (width > 0) max(1, maxPixels / width) else 0

        fun add(frame: ArgbImage): Step {
            if (frames == 0) {
                width = frame.width
                height = frame.height
                first = frame
                prev = frame
                prevRows = rowsOf(frame)
                last = frame
                frames = 1
                return Step(0, 0, first = true, done = false)
            }
            require(frame.width == width && frame.height == height) { "frames must have the same size" }
            val nextRows = rowsOf(frame)
            val m = match(prevRows!!, nextRows, barFirst, barLast)
            if (m.offset < 0 && !jumps) return Step(-1, 0, first = false, done = false)
            prev = frame
            prevRows = nextRows
            last = frame
            frames++
            if (m.offset == 0) return Step(0, 0, first = false, done = false)
            if (out == null) {
                // The first frame waited for the second one's fixed footer.
                footer = m.footer
                append(first!!, 0, height - footer)
                first = null
            }
            footer = m.footer
            val added = if (m.offset > 0) append(frame, height - m.footer - m.offset, height - m.footer)
            else append(frame, m.header, height - m.footer) // a jump (new page): no shared rows
            return Step(m.offset, added, first = false, done = outHeight >= maxHeight)
        }

        /**
         * The stitched image, with the last frame's fixed footer once at the bottom. Returns the
         * first frame alone when every later frame was identical, or null before any frame.
         */
        fun result(): ArgbImage? {
            stitched?.let { return it }
            if (outHeight == 0 || out == null) return first.also { stitched = it }
            val lastFrame = last
            if (lastFrame != null && footer > 0) append(lastFrame, height - footer, height)
            flipOutput()
            val h = outHeight
            val pixels = out!!.copyOf(width * h)
            out = null
            return ArgbImage(width, h, pixels).also { stitched = it }
        }

        /**
         * The stitched rows without the exact-size copy [result] makes, for a caller that copies
         * them once more anyway (into a Bitmap): [Raw.pixels] holds [Raw.height] rows of
         * [Raw.width] from its start and may be longer. The frames are let go first, so only the
         * output buffer stays alive; the stitcher is spent afterwards.
         */
        fun finishRaw(): Raw? {
            stitched?.let { return Raw(it.width, it.height, it.pixels) }
            val lastFrame = last
            first.takeIf { outHeight == 0 || out == null }?.let { f ->
                release(); return Raw(f.width, f.height, f.pixels)
            }
            if (lastFrame != null && footer > 0) append(lastFrame, height - footer, height)
            flipOutput()
            val raw = out?.let { Raw(width, outHeight, it) }
            release(); out = null
            return raw
        }

        private fun release() { first = null; prev = null; prevRows = null; last = null }

        /** Row features in reading order: bottom row first for an [upward] stitch. */
        private fun rowsOf(frame: ArgbImage): Rows {
            val r = rows(frame)
            return if (upward) Rows(r.height, r.exact.reversedArray(), r.coarse.reversedArray()) else r
        }

        /** An [upward] stitch built its output bottom row first: put the rows in screen order, in place. */
        private fun flipOutput() {
            val o = out ?: return
            if (!upward || outHeight < 2) return
            val tmp = IntArray(width)
            var a = 0
            var b = outHeight - 1
            while (a < b) {
                System.arraycopy(o, a * width, tmp, 0, width)
                System.arraycopy(o, b * width, o, a * width, width)
                System.arraycopy(tmp, 0, o, b * width, width)
                a++; b--
            }
        }

        private fun append(src: ArgbImage, y0: Int, y1: Int): Int {
            var n = y1 - y0
            if (n <= 0 || width <= 0) return 0
            n = minOf(n, maxHeight - outHeight)
            if (n <= 0) return 0
            val need = (outHeight + n) * width
            if (out == null) out = IntArray(minOf(maxPixels, max(need, width * height * 2)))
            if (need > out!!.size) {
                var cap = max(need, out!!.size * 2)
                if (cap > maxPixels) cap = maxPixels
                out = out!!.copyOf(cap)
            }
            if (upward) {
                // Reading row r of the reversed frame is screen row height - 1 - r.
                for (k in 0 until n) System.arraycopy(src.pixels, (height - 1 - y0 - k) * width, out!!, (outHeight + k) * width, width)
            } else System.arraycopy(src.pixels, y0 * width, out!!, outHeight * width, n * width)
            outHeight += n
            return n
        }
    }

    /** Rows of [width] pixels, [height] of them from the start of [pixels] (see [Stitcher.finishRaw]). */
    class Raw(val width: Int, val height: Int, val pixels: IntArray)

    /** A streaming stitcher for callers that receive frames one at a time; [stitch] is its batch form. */
    fun stitch(upward: Boolean = false, jumps: Boolean = true, top: Int = 0, bottom: Int = 0): Stitcher =
        Stitcher(upward = upward, jumps = jumps, top = top, bottom = bottom)

    /**
     * Stitches [frames] (in capture order) into one tall image: the fixed header of the first
     * frame once at the top, the new content of every frame, and the fixed footer once at the end.
     * Identical consecutive frames add nothing; a frame without overlap is appended whole.
     */
    fun stitch(frames: List<ArgbImage>): ArgbImage {
        require(frames.isNotEmpty()) { "no frames" }
        val stitcher = stitch()
        frames.forEach { stitcher.add(it) }
        return stitcher.result() ?: error("no stitched frame")
    }

    /** About 48 MB of ARGB pixels; the app passes a width-based cap as well. */
    const val DEFAULT_MAX_PIXELS = 12_000_000
}
