package org.quesel.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Random
import kotlin.math.max

/**
 * Pins [RowMatch] to the implementation it replaced: [Old] is the old two-pass `rows()` and the
 * unbounded `best()`, copied verbatim except for the type names. The early exit may return a
 * different below-minimum fallback (the caller discards it), so a score is compared only when the
 * old code accepted it; every `match()` outcome is compared exactly.
 */
class RowMatchReferenceTest {
    private object Old {
        class R(val height: Int, val exact: LongArray, val coarse: LongArray)

        fun rows(img: ArgbImage): R {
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
            return R(h, exact, coarse)
        }

        fun best(a: R, b: R, top: Int, bottom: Int, minOverlap: Int, exact: Boolean): Pair<Int, Float>? {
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
                if (score > bestScore) { bestScore = score; bestOffset = d }
                d++
            }
            return if (bestOffset < 0) null else bestOffset to bestScore
        }

        fun match(a: R, b: R, top: Int = 0, bottom: Int = 0): LongShot.Match {
            val h = a.height
            val cap = max(1, h / 3)
            val bar0 = top.coerceIn(0, cap)
            val bar1 = bottom.coerceIn(0, cap)
            val same = BooleanArray(h) { a.exact[it] == b.exact[it] }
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
            val first = exact?.takeIf { it.second >= 0.7f }
                ?: best(a, b, header, h - footer, minOverlap, exact = false)
                    ?.takeIf { it.second >= 0.55f }
                ?: return LongShot.Match(-1, header, footer)
            return LongShot.Match(first.first, header, footer)
        }

        private fun lum(p: Int): Int =
            (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
    }

    /** A text-like page with varied colour so luminance buckets see more than greys. */
    private fun page(width: Int, height: Int, seed: Int = 1): ArgbImage {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val glyph = ((x + seed) / 5 + (y + seed) / 11) % 4 == 0
                val r = if (glyph) 25 else 230 - (y + seed * 13) % 80
                val g = (x * 3 + y + seed * 29) and 0xff
                val b = (x * 7 + y * 5 + seed * 11) and 0xff
                px[y * width + x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return ArgbImage(width, height, px)
    }

    /** A page whose rows repeat every [period] rows: many offsets score equally. */
    private fun periodicPage(width: Int, height: Int, period: Int): ArgbImage {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val r = (x * 13 + (y % period) * 29) and 0xff
                val g = (x * 3 + (y % period) * 7) and 0xff
                val b = ((x + y % period) * 5) and 0xff
                px[y * width + x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return ArgbImage(width, height, px)
    }

    private fun cut(src: ArgbImage, top: Int, height: Int): ArgbImage {
        val px = IntArray(src.width * height)
        for (y in 0 until height) System.arraycopy(src.pixels, (top + y) * src.width, px, y * src.width, src.width)
        return ArgbImage(src.width, height, px)
    }

    /** A scrolled-again frame: small per-channel changes keep the coarse signature, not the hash. */
    private fun noisy(src: ArgbImage, amount: Int, seed: Int = 7): ArgbImage {
        val rnd = Random(seed.toLong())
        val px = IntArray(src.pixels.size) { i ->
            val p = src.pixels[i]
            fun channel(shift: Int): Int =
                (((p shr shift) and 0xff) + rnd.nextInt(2 * amount + 1) - amount).coerceIn(0, 255)
            (0xff shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
        return ArgbImage(src.width, src.height, px)
    }

    private fun assertRowsSame(want: Old.R, got: Rows, what: String) {
        assertEquals("$what height", want.height, got.height)
        assertArrayEquals("$what exact", want.exact, got.exact)
        assertArrayEquals("$what coarse", want.coarse, got.coarse)
    }

    private fun assertMatchSame(want: LongShot.Match, got: LongShot.Match, what: String) {
        assertEquals("$what offset", want.offset, got.offset)
        assertEquals("$what header", want.header, got.header)
        assertEquals("$what footer", want.footer, got.footer)
    }

    /** The bound must not lose an accepted offset or change its score. */
    private fun assertBestSame(
        oldA: Old.R,
        oldB: Old.R,
        newA: Rows,
        newB: Rows,
        top: Int,
        bottom: Int,
        minOverlap: Int,
        percent: Int,
        exact: Boolean,
        what: String,
    ) {
        val want = Old.best(oldA, oldB, top, bottom, minOverlap, exact)
        val got = RowMatch.best(newA, newB, top, bottom, minOverlap, percent, exact)
        val accepted = want != null && want.second >= percent / 100f
        if (accepted) {
            assertNotNull("$what: the old code accepted ${want.first}, the new code found nothing", got)
            val found = checkNotNull(got) { "$what lost ${want.first}" }
            assertEquals("$what offset", want.first, found.first)
            assertEquals("$what score", want.second, found.second, 0f)
        } else if (got != null) {
            assertTrue("$what returned an unaccepted $got", got.second < percent / 100f)
        }
    }

    private fun assertBestSameOnPairs(oldA: Old.R, oldB: Old.R, newA: Rows, newB: Rows, what: String) {
        val combos = listOf(
            Triple(0, 0, 16),
            Triple(oldA.height / 10, oldA.height / 12, max(16, oldA.height / 20)),
            Triple(oldA.height / 5, 0, max(16, oldA.height / 10)),
        )
        for ((top, bottom, minOverlap) in combos) {
            for (exact in listOf(true, false)) {
                assertBestSame(oldA, oldB, newA, newB, top, oldA.height - bottom, minOverlap,
                    if (exact) 70 else 55, exact, "$what top=$top bottom=$bottom exact=$exact")
            }
        }
    }

    @Test
    fun rowsMatchTheOldTwoPassImplementation() {
        val images = mutableListOf<ArgbImage>()
        for (width in listOf(1, 5, 15, 16, 17, 31, 64, 97)) {
            images += page(width, 40, seed = width)
        }
        val rnd = Random(42)
        images += ArgbImage(64, 300, IntArray(64 * 300) { rnd.nextInt() })
        images += ArgbImage(32, 50, IntArray(32 * 50) { 0xff102030.toInt() })
        val base = page(96, 400)
        images += base
        images += noisy(base, amount = 3)
        images += cut(base, 130, 200)
        for (img in images) assertRowsSame(Old.rows(img), RowMatch.rows(img), "synthetic ${img.width}x${img.height}")

        val dir = Fixtures.file("ocr/images")
        assumeTrue("OCR image fixtures are missing", dir.isDirectory)
        val files = (dir.listFiles { file -> file.extension == "png" } ?: emptyArray()).sortedBy { it.name }
        assumeTrue("OCR image fixtures are missing", files.isNotEmpty())
        for (file in files) {
            val img = Fixtures.loadImage("ocr/images/${file.name}")
            assertRowsSame(Old.rows(img), RowMatch.rows(img), file.name)
        }
    }

    @Test
    fun matchAndScoresMatchTheOldImplementation() {
        val base = page(96, 900)
        val other = page(96, 900, seed = 23)
        val periodic = periodicPage(96, 900, period = 40)
        val pairs = listOf(
            "scrolled" to (cut(base, 0, 500) to cut(base, 130, 500)),
            "scrolled 1px" to (cut(base, 0, 500) to cut(base, 1, 500)),
            "coarse only" to (cut(base, 0, 500) to noisy(cut(base, 130, 500), amount = 3)),
            "no overlap" to (cut(base, 0, 500) to cut(other, 100, 500)),
            "identical" to (cut(base, 0, 500) to cut(base, 0, 500)),
            "periodic" to (cut(periodic, 0, 500) to cut(periodic, 160, 500)),
        )
        for ((name, pair) in pairs) {
            val (a, b) = pair
            val oldA = Old.rows(a)
            val oldB = Old.rows(b)
            val newA = RowMatch.rows(a)
            val newB = RowMatch.rows(b)
            assertRowsSame(oldA, newA, name)
            assertRowsSame(oldB, newB, name)
            for ((top, bottom) in listOf(0 to 0, 24 to 16, 100 to 0)) {
                assertMatchSame(Old.match(oldA, oldB, top, bottom), RowMatch.match(newA, newB, top, bottom),
                    "$name top=$top bottom=$bottom")
            }
            assertBestSameOnPairs(oldA, oldB, newA, newB, name)
        }
    }

    @Test
    fun fixtureFramesMatchTheOldImplementation() {
        val dir = Fixtures.file("ocr/images")
        assumeTrue("OCR image fixtures are missing", dir.isDirectory)
        val files = (dir.listFiles { file -> file.extension == "png" } ?: emptyArray()).sortedBy { it.name }
        assumeTrue("OCR image fixtures are missing", files.isNotEmpty())
        for (file in files) {
            val img = Fixtures.loadImage("ocr/images/${file.name}")
            val frameHeight = img.height / 2
            val first = cut(img, 0, frameHeight)
            val second = cut(img, frameHeight / 4, frameHeight)
            val oldFirst = Old.rows(first)
            val oldSecond = Old.rows(second)
            val newFirst = RowMatch.rows(first)
            val newSecond = RowMatch.rows(second)
            assertMatchSame(Old.match(oldFirst, oldSecond), RowMatch.match(newFirst, newSecond), file.name)
            assertMatchSame(Old.match(oldFirst, oldSecond, 24, 16), RowMatch.match(newFirst, newSecond, 24, 16),
                "${file.name} bars")
            assertBestSameOnPairs(oldFirst, oldSecond, newFirst, newSecond, file.name)
        }
    }

    @Test
    fun timingOldVersusNew() {
        val base = page(1080, 2800)
        val a = cut(base, 0, 2400)
        val b = cut(base, 173, 2400)
        // Warm up both implementations before the measured runs.
        repeat(2) {
            Old.match(Old.rows(a), Old.rows(b))
            RowMatch.match(RowMatch.rows(a), RowMatch.rows(b))
        }
        val rounds = 3
        var oldNanos = 0L
        var newNanos = 0L
        for (i in 0 until rounds) {
            var start = System.nanoTime()
            val oldMatch = Old.match(Old.rows(a), Old.rows(b))
            oldNanos += System.nanoTime() - start
            start = System.nanoTime()
            val newMatch = RowMatch.match(RowMatch.rows(a), RowMatch.rows(b))
            newNanos += System.nanoTime() - start
            assertEquals(oldMatch.offset, newMatch.offset)
        }
        println(
            "RowMatch 1080x2400 rows+match: old ${oldNanos / rounds / 1_000_000.0} ms, " +
                "new ${newNanos / rounds / 1_000_000.0} ms",
        )
    }

    @Test
    fun earlyExitDropsACandidateThatCannotReachTheMinimumRatio() {
        val h = 200
        // Five matching rows at offset 20; every other row is unique to its frame.
        val aExact = LongArray(h) { 1_000L + it }
        val bExact = LongArray(h) { 5_000L + it }
        for (i in 0 until 5) bExact[i] = aExact[20 + i]
        val old = Old.best(
            Old.R(h, aExact, LongArray(h)), Old.R(h, bExact, LongArray(h)),
            0, h, 16, exact = true,
        )
        assertEquals(20, old?.first)
        assertNull(
            "5 of 180 rows can never reach 70 %, so the bound abandons the offset",
            RowMatch.best(Rows(h, aExact, LongArray(h)), Rows(h, bExact, LongArray(h)), 0, h, 16, 70, true),
        )
    }

    @Test
    fun emptyOverlapRangeHasNoCandidate() {
        val img = page(32, 64)
        val rows = RowMatch.rows(img)
        assertNull(RowMatch.best(rows, rows, 0, 64, 64, 70, exact = true))
    }
}
