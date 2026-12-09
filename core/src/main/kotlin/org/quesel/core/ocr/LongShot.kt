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
     * Streaming stitcher: frames are added in capture order; it keeps the previous frame's row
     * hashes, the first frame until the first overlap is known, and the output rows in small
     * bands (see [finishBands]) capped at [maxPixels]. [upward] reads every frame bottom row
     * first and reverses the output at the end; with [jumps] false a frame without overlap is
     * left out (offset -1) instead of being appended as a new page.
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
        /** The stitched rows, [BAND_ROWS] at a time; a smaller last band at the pixel cap. */
        private var bands: MutableList<IntArray?> = ArrayList()
        private var outHeight = 0
        private var footer = 0
        private var frames = 0
        private var last: ArgbImage? = null
        private var stitched: ArgbImage? = null
        val frameCount: Int get() = frames
        val outputHeight: Int get() = outHeight
        private val maxHeight: Int get() = if (width > 0) max(1, maxPixels / width) else 0
        private companion object {
            /** Rows per output band: 128 x 1080 px is about 0.5 MB, small enough to release promptly. */
            const val BAND_ROWS = 128
        }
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
            if (bands.isEmpty()) {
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
        /** The stitched image, or the first frame alone when every later frame was identical. */
        fun result(): ArgbImage? {
            stitched?.let { return it }
            if (bands.isEmpty()) return first.also { stitched = it }
            finishOutput()
            val h = outHeight
            val pixels = IntArray(width * h)
            copyOutputTo(pixels)
            bands = ArrayList()
            return ArgbImage(width, h, pixels).also { stitched = it }
        }
        /** The stitched rows as one exact-size array ([Raw.pixels]); see [finishBands] for the app. */
        fun finishRaw(): Raw? {
            stitched?.let { return Raw(it.width, it.height, it.pixels) }
            if (bands.isEmpty()) {
                val f = first ?: return null
                release(); return Raw(f.width, f.height, f.pixels)
            }
            finishOutput()
            val pixels = IntArray(width * outHeight)
            copyOutputTo(pixels)
            bands = ArrayList()
            return Raw(width, outHeight, pixels)
        }
        /**
         * The stitched rows in bands ([BAND_ROWS] rows each): the caller copies a band into its
         * Bitmap and may set the entry to null before the next one, so the Java heap shrinks while
         * the bitmap is filled instead of holding a second full image. No copy is made.
         */
        fun finishBands(): RawBands? {
            stitched?.let { return RawBands(it.width, it.height, it.height, mutableListOf(it.pixels)) }
            if (bands.isEmpty()) {
                val f = first ?: return null
                release(); return RawBands(f.width, f.height, f.height, mutableListOf(f.pixels))
            }
            finishOutput()
            val raw = RawBands(width, outHeight, BAND_ROWS, bands)
            bands = ArrayList()
            return raw
        }
        /** Appends the last frame's footer, flips an upward output and lets the frames go. */
        private fun finishOutput() {
            val lastFrame = last
            if (lastFrame != null && footer > 0) append(lastFrame, height - footer, height)
            flipOutput()
            release()
        }
        private fun release() { first = null; prev = null; prevRows = null; last = null }
        /** Row features in reading order: bottom row first for an [upward] stitch. */
        private fun rowsOf(frame: ArgbImage): Rows {
            val r = rows(frame)
            return if (upward) Rows(r.height, r.exact.reversedArray(), r.coarse.reversedArray()) else r
        }
        private fun bandAt(row: Int): IntArray = bands[row / BAND_ROWS]!!
        private fun getRow(row: Int, dst: IntArray) { System.arraycopy(bandAt(row), (row % BAND_ROWS) * width, dst, 0, width) }
        private fun setRow(row: Int, src: IntArray) { System.arraycopy(src, 0, bandAt(row), (row % BAND_ROWS) * width, width) }
        /** An [upward] stitch built its output bottom row first: put the rows in screen order, in place. */
        private fun flipOutput() {
            if (!upward || outHeight < 2) return
            val top = IntArray(width); val bottom = IntArray(width)
            var a = 0; var b = outHeight - 1
            while (a < b) {
                getRow(a, top); getRow(b, bottom)
                setRow(a, bottom); setRow(b, top)
                a++; b--
            }
        }
        /** The band at [index], allocated full except when the pixel cap leaves fewer rows. */
        private fun band(index: Int): IntArray {
            while (bands.size <= index) {
                val rows = minOf(BAND_ROWS, maxHeight - bands.size * BAND_ROWS).coerceAtLeast(1)
                bands.add(IntArray(rows * width))
            }
            return bands[index]!!
        }
        private fun append(src: ArgbImage, y0: Int, y1: Int): Int {
            var n = minOf(y1 - y0, maxHeight - outHeight)
            if (n <= 0 || width <= 0) return 0
            var done = 0
            while (done < n) {
                val rowInBand = outHeight % BAND_ROWS
                val band = band(outHeight / BAND_ROWS)
                val take = minOf(n - done, BAND_ROWS - rowInBand)
                if (upward) {
                    // Reading row r of the reversed frame is screen row height - 1 - r.
                    for (k in 0 until take) {
                        System.arraycopy(src.pixels, (height - 1 - y0 - done - k) * width, band, (rowInBand + k) * width, width)
                    }
                } else {
                    System.arraycopy(src.pixels, (y0 + done) * width, band, rowInBand * width, take * width)
                }
                outHeight += take; done += take
            }
            return n
        }
        private fun copyOutputTo(dst: IntArray) {
            var offset = 0; var remaining = outHeight * width
            for (band in bands) {
                if (remaining <= 0) break
                val n = minOf(band!!.size, remaining)
                System.arraycopy(band, 0, dst, offset, n)
                offset += n; remaining -= n
            }
        }
    }
    /** Rows of [width] pixels, [height] of them from the start of [pixels] (see [Stitcher.finishRaw]). */
    class Raw(val width: Int, val height: Int, val pixels: IntArray)
    /** Stitched rows in bands of [bandRows] rows in screen order; a band may be set to null once copied. */
    class RawBands(val width: Int, val height: Int, val bandRows: Int, val bands: MutableList<IntArray?>)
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