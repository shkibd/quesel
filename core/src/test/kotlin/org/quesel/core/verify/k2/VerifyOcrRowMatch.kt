package org.quesel.core.verify.k2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.LongShot
import org.quesel.core.ocr.RowMatch
import org.quesel.core.ocr.Rows
import java.io.File
import java.util.Random
import kotlin.math.max

/**
 * [RowMatch] at 421d694 against the rewritten one: row hashes, coarse signatures, every match
 * field and the raw score bits. Ties and the early-exit pruning get many repeated hash values.
 */
class VerifyRowMatchDifferentialTest {
    private fun assertMatchSame(want: LongShot.Match, got: LongShot.Match, label: String) {
        assertEquals("$label: offset", want.offset, got.offset)
        assertEquals("$label: header", want.header, got.header)
        assertEquals("$label: footer", want.footer, got.footer)
    }

    private fun compareMatch(
        oldA: V2OldRows, oldB: V2OldRows, newA: Rows, newB: Rows,
        top: Int, bottom: Int, label: String,
    ): Boolean {
        val before = V2Support.outcome { V2OldRowMatch.match(oldA, oldB, top, bottom) }
        val after = V2Support.outcome { RowMatch.match(newA, newB, top, bottom) }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            val oldMatch = before.value as LongShot.Match
            val newMatch = after.value as LongShot.Match
            assertMatchSame(oldMatch, newMatch, label)
            return oldMatch.offset >= 0
        }
        return false
    }

    private fun compareBest(
        oldA: V2OldRows, oldB: V2OldRows, newA: Rows, newB: Rows,
        top: Int, bottom: Int, minOverlap: Int, percent: Int, exact: Boolean, label: String,
    ): Boolean {
        val before = V2Support.outcome { V2OldRowMatch.best(oldA, oldB, top, bottom, minOverlap, percent, exact) }
        val after = V2Support.outcome { RowMatch.best(newA, newB, top, bottom, minOverlap, percent, exact) }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            val oldPair = before.value as Pair<Int, Float>?
            val newPair = after.value as Pair<Int, Float>?
            if (oldPair == null || newPair == null) {
                assertEquals("$label: one side found no candidate", oldPair, newPair)
                return false
            }
            assertEquals("$label: offset", oldPair.first, newPair.first)
            V2Support.assertFloatBits(oldPair.second, newPair.second, "$label: score")
            return true
        }
        return false
    }

    private fun makeRows(height: Int, exact: LongArray, coarse: LongArray): Rows = Rows(height, exact, coarse)

    private fun oldRows(height: Int, exact: LongArray, coarse: LongArray): V2OldRows =
        V2OldRows(height, exact, coarse)

    @Test
    fun handPickedHeightsAndBars() {
        val random = Random(2026121211L)
        for (height in listOf(0, 1, 2, 31, 32, 33, 63, 64, 100)) {
            val exact = LongArray(height) { random.nextLong() }
            val coarse = LongArray(height) { random.nextLong() }
            val oldA = oldRows(height, exact.copyOf(), coarse.copyOf())
            val oldB = oldRows(height, exact.copyOf(), coarse.copyOf())
            val newA = makeRows(height, exact.copyOf(), coarse.copyOf())
            val newB = makeRows(height, exact.copyOf(), coarse.copyOf())
            for ((top, bottom) in listOf(0 to 0, 1 to 1, -5 to 0, 0 to -5, height to 0, 0 to height, height / 3 to height / 3)) {
                compareMatch(oldA, oldB, newA, newB, top, bottom, "height=$height top=$top bottom=$bottom")
            }
        }
    }

    @Test
    fun identicalAndPeriodicRowsPreferTheLargestOverlap() {
        val height = 200
        val identical = LongArray(height) { 7L }
        val zeroCoarse = LongArray(height) { 0L }
        val oldA = oldRows(height, identical, zeroCoarse)
        val oldB = oldRows(height, identical.copyOf(), zeroCoarse.copyOf())
        val newA = makeRows(height, identical.copyOf(), zeroCoarse.copyOf())
        val newB = makeRows(height, identical.copyOf(), zeroCoarse.copyOf())
        compareMatch(oldA, oldB, newA, newB, 0, 0, "identical rows")
        compareMatch(oldA, oldB, newA, newB, 10, 10, "identical rows bars")
        compareBest(oldA, oldB, newA, newB, 0, height, 16, 70, true, "identical best")
        compareBest(oldA, oldB, newA, newB, 0, height, 16, 55, false, "identical coarse best")

        val periodic = LongArray(height) { (it % 37).toLong() }
        val periodicCoarse = LongArray(height) { (it % 16).toLong() }
        val periodicOldA = oldRows(height, periodic, periodicCoarse)
        val periodicOldB = oldRows(height, periodic.copyOf(), periodicCoarse.copyOf())
        val periodicNewA = makeRows(height, periodic.copyOf(), periodicCoarse.copyOf())
        val periodicNewB = makeRows(height, periodic.copyOf(), periodicCoarse.copyOf())
        for ((top, bottom) in listOf(0 to 0, 10 to 0, 0 to 10, 50 to 50)) {
            compareMatch(periodicOldA, periodicOldB, periodicNewA, periodicNewB, top, bottom,
                "periodic top=$top bottom=$bottom")
        }
        compareBest(periodicOldA, periodicOldB, periodicNewA, periodicNewB, 0, height, 16, 70, true, "periodic best")
    }

    @Test
    fun earlyExitAndFallbackCases() {
        val height = 200
        val aExact = LongArray(height) { 1_000L + it }
        val bExact = LongArray(height) { 5_000L + it }
        for (i in 0 until 5) bExact[i] = aExact[20 + i]
        val oldA = oldRows(height, aExact, LongArray(height))
        val oldB = oldRows(height, bExact, LongArray(height))
        val newA = makeRows(height, aExact.copyOf(), LongArray(height))
        val newB = makeRows(height, bExact.copyOf(), LongArray(height))
        compareBest(oldA, oldB, newA, newB, 0, height, 16, 70, true, "below 70 percent")
        compareBest(oldA, oldB, newA, newB, 0, height, 16, 0, true, "unbounded below 70 percent")
        compareBest(oldA, oldB, newA, newB, 0, height, height, 70, true, "empty overlap range")
        compareBest(oldA, oldB, newA, newB, 0, height, height + 1, 70, true, "negative overlap range")
    }

    private fun rows(random: Random, height: Int): Rows {
        val pool = 1 + random.nextInt(5)
        val exactPool = LongArray(pool) { random.nextLong() }
        val coarsePool = LongArray(pool) { random.nextInt(8).toLong() }
        val exact = LongArray(height) { exactPool[random.nextInt(pool)] }
        val coarse = LongArray(height) { coarsePool[random.nextInt(pool)] }
        return Rows(height, exact, coarse)
    }

    private fun toOld(new: Rows): V2OldRows = V2OldRows(new.height, new.exact.copyOf(), new.coarse.copyOf())

    /** The second frame is the first scrolled by a few rows: the matcher must accept the offset. */
    private fun shiftedPair(random: Random, height: Int): Pair<Rows, Rows> {
        val a = rows(random, height)
        val shift = 1 + random.nextInt((height / 3).coerceAtLeast(1))
        val exact = LongArray(height) { i ->
            val source = i + shift
            if (source < height) a.exact[source] else random.nextLong()
        }
        val coarse = LongArray(height) { i ->
            val source = i + shift
            if (source < height) a.coarse[source] else random.nextInt(8).toLong()
        }
        return a to Rows(height, exact, coarse)
    }

    @Test
    fun scoresExactlyAtTheAcceptanceThreshold() {
        val height = 100
        val a = LongArray(height) { if (it < 80) it.toLong() else 1000L + (it - 80) }
        fun b(matched: Int) = LongArray(height) { i -> if (i < matched) 1000L + i else 5000L + i }

        for (matched in listOf(14, 11)) {
            val bLongs = b(matched)
            val oldA = oldRows(height, a.copyOf(), a.copyOf())
            val oldB = oldRows(height, bLongs.copyOf(), bLongs.copyOf())
            val newA = makeRows(height, a.copyOf(), a.copyOf())
            val newB = makeRows(height, bLongs.copyOf(), bLongs.copyOf())
            val score = matched.toFloat() / 20f
            compareBest(oldA, oldB, newA, newB, 0, height, 16, 70, true, "exact $matched/20=$score at 70")
            compareBest(oldA, oldB, newA, newB, 0, height, 16, 55, true, "exact $matched/20=$score at 55")
            compareBest(oldA, oldB, newA, newB, 0, height, 16, 55, false, "coarse $matched/20=$score at 55")
            compareMatch(oldA, oldB, newA, newB, 0, 0, "match $matched/20=$score")
        }
    }

    @Test
    fun seededRandomMatchAndBest() {
        val random = Random(2026121212L)
        var accepted = 0
        repeat(10_000) { index ->
            val height = random.nextInt(96)
            val pair = if (index % 2 == 0) {
                shiftedPair(random, height)
            } else {
                rows(random, height) to rows(random, height)
            }
            val newA = pair.first
            val newB = pair.second
            val oldA = toOld(newA)
            val oldB = toOld(newB)
            val top = random.nextInt(height + 11) - 5
            val bottom = random.nextInt(height + 11) - 5
            if (compareMatch(oldA, oldB, newA, newB, top, bottom, "random match #$index height=$height")) accepted++
        }
        var candidates = 0
        repeat(2000) { index ->
            val height = 1 + random.nextInt(120)
            val pair = if (index % 2 == 0) {
                shiftedPair(random, height)
            } else {
                rows(random, height) to rows(random, height)
            }
            val newA = pair.first
            val newB = pair.second
            val oldA = toOld(newA)
            val oldB = toOld(newB)
            val top = random.nextInt(height / 2 + 1)
            val span = 1 + random.nextInt(height - top)
            val bottom = top + span
            val minOverlap = random.nextInt(span + 3) - 1
            val percent = intArrayOf(-10, 0, 50, 55, 70, 100, 101)[random.nextInt(7)]
            val exact = random.nextBoolean()
            if (compareBest(oldA, oldB, newA, newB, top, bottom, minOverlap, percent, exact,
                    "random best #$index height=$height")) candidates++
        }
        assertTrue("only $accepted accepted matches; the comparison would be vacuous", accepted > 1000)
        assertTrue("only $candidates best candidates; the comparison would be vacuous", candidates > 500)
    }

    @Test
    fun rowsHashRandomImages() {
        val random = Random(2026121213L)
        repeat(10_000) { index ->
            val width = 1 + random.nextInt(40)
            val height = 1 + random.nextInt(40)
            val pixels = IntArray(width * height) {
                when (random.nextInt(5)) {
                    0 -> 0xff102030.toInt()
                    1 -> -1
                    2 -> 0
                    else -> random.nextInt()
                }
            }
            val image = ArgbImage(width, height, pixels)
            val old = V2OldRowMatch.rows(image)
            val new = RowMatch.rows(image)
            assertEquals("rows #$index height", old.height, new.height)
            assertEquals("rows #$index exact", old.exact.toList(), new.exact.toList())
            assertEquals("rows #$index coarse", old.coarse.toList(), new.coarse.toList())
        }
    }

    @Test
    fun fixtureFramesMatch() {
        val dir = V2Support.fixture("ocr/images")
        assumeTrue("fixtures dir missing", dir.isDirectory)
        val files = (dir.listFiles { file -> file.extension == "png" } ?: emptyArray()).sortedBy { it.name }
        assumeTrue("no fixture images", files.isNotEmpty())
        for (file in files) {
            val relative = "ocr/images/${file.name}"
            val image = V2Support.loadImage(relative)
            val frameHeight = max(1, image.height / 2)
            val first = cut(image, 0, frameHeight)
            val second = cut(image, minOf(frameHeight / 4, image.height - 1), frameHeight)
            val oldFirst = V2OldRowMatch.rows(first)
            val oldSecond = V2OldRowMatch.rows(second)
            val newFirst = RowMatch.rows(first)
            val newSecond = RowMatch.rows(second)
            assertEquals("$relative exact", oldFirst.exact.toList(), newFirst.exact.toList())
            assertEquals("$relative coarse", oldFirst.coarse.toList(), newFirst.coarse.toList())
            compareMatch(oldFirst, oldSecond, newFirst, newSecond, 0, 0, relative)
            compareMatch(oldFirst, oldSecond, newFirst, newSecond, 24, 16, "$relative bars")
            compareBest(oldFirst, oldSecond, newFirst, newSecond, 0, frameHeight, 16, 70, true, "$relative best")
            compareBest(oldFirst, oldSecond, newFirst, newSecond, 0, frameHeight, 16, 55, false, "$relative best coarse")
        }
    }

    private fun cut(src: ArgbImage, top: Int, height: Int): ArgbImage {
        val safeHeight = minOf(height, src.height - top)
        val px = IntArray(src.width * safeHeight)
        for (y in 0 until safeHeight) {
            System.arraycopy(src.pixels, (top + y) * src.width, px, y * src.width, src.width)
        }
        return ArgbImage(src.width, safeHeight, px)
    }
}
