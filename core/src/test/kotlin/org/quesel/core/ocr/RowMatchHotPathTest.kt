package org.quesel.core.ocr

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 4.10.1: the hash-vote search must return exactly the match of 421d694's pruned O(H^2) scan
 * ([OldRowMatch421]); it falls back to that scan when the frames are too repetitive to vote.
 */
class RowMatchHotPathTest {
    private fun assertSameMatch(expected: LongShot.Match, actual: LongShot.Match, label: String) {
        assertEquals("$label offset", expected.offset, actual.offset)
        assertEquals("$label header", expected.header, actual.header)
        assertEquals("$label footer", expected.footer, actual.footer)
    }

    private fun assertBestSame(
        a: Rows,
        b: Rows,
        top: Int,
        bottom: Int,
        minOverlap: Int,
        percent: Int,
        exact: Boolean,
        label: String,
    ) {
        val expected = OldRowMatch421.best(a, b, top, bottom, minOverlap, percent, exact)
        val actual = RowMatch.best(a, b, top, bottom, minOverlap, percent, exact)
        val accepted = expected != null && expected.second >= percent / 100f
        if (accepted) {
            val want = checkNotNull(expected) { "$label: accepted result vanished" }
            assertNotNull("$label: the old scan accepted ${want.first}, the vote found nothing", actual)
            val found = checkNotNull(actual)
            assertEquals("$label offset", want.first, found.first)
            assertEquals("$label score", want.second, found.second, 0f)
        } else if (actual != null) {
            assertTrue("$label returned a non-accepted $actual", actual.second < percent / 100f)
        }
    }

    private fun checkPair(label: String, a: Rows, b: Rows) {
        for ((top, bottom) in listOf(0 to 0, a.height / 9 to a.height / 11, a.height / 4 to 0)) {
            assertSameMatch(OldRowMatch421.match(a, b, top, bottom), RowMatch.match(a, b, top, bottom), "$label top=$top bottom=$bottom")
            val lo = maxOf(16, (a.height - top - bottom) / 20)
            for (exact in listOf(true, false)) {
                assertBestSame(a, b, top, a.height - bottom, lo, if (exact) 70 else 55, exact, "$label top=$top bottom=$bottom exact=$exact")
            }
        }
    }

    @Test
    fun framesWithFewDistinctRowsMatchTheOldSearch() {
        val random = Random(20261211)
        for (round in 0 until 400) {
            val h = 32 + random.nextInt(600)
            val alphabet = intArrayOf(2, 3, 8, 64, Int.MAX_VALUE)[round % 5]
            val exactA = LongArray(h) { random.nextInt(alphabet).toLong() }
            val exactB = LongArray(h) { random.nextInt(alphabet).toLong() }
            val coarseA = LongArray(h) { random.nextInt(if (alphabet == Int.MAX_VALUE) 8 else alphabet).toLong() }
            val coarseB = LongArray(h) { random.nextInt(if (alphabet == Int.MAX_VALUE) 8 else alphabet).toLong() }
            checkPair("round $round h=$h alphabet=$alphabet", Rows(h, exactA, coarseA), Rows(h, exactB, coarseB))
        }
    }

    @Test
    fun scrolledPeriodicAndBlankFramesMatchTheOldSearch() {
        val random = Random(7)
        for (h in intArrayOf(64, 400, 1000, 2400)) {
            for (offset in intArrayOf(1, 17, h / 4, h / 2)) {
                val base = LongArray(h) { random.nextInt(4).toLong() }
                val a = Rows(h, base.copyOf(), LongArray(h) { random.nextInt(3).toLong() })
                val bExact = LongArray(h) { if (it + offset < h) base[it + offset] else random.nextInt(4).toLong() }
                val b = Rows(h, bExact, LongArray(h) { random.nextInt(3).toLong() })
                checkPair("scrolled h=$h offset=$offset", a, b)

                val blank = Rows(h, LongArray(h), LongArray(h))
                checkPair("blank h=$h offset=$offset", blank, Rows(h, LongArray(h) { if (it % 31 == 0) 1 else 0 }, LongArray(h)))
            }
        }
    }

    @Test
    fun ocrFixtureFramesMatchTheOldSearch() {
        val dir = Fixtures.file("ocr/images")
        assumeTrue("OCR image fixtures are missing", dir.isDirectory)
        val files = (dir.listFiles { file -> file.extension == "png" } ?: emptyArray()).sortedBy { it.name }
        assumeTrue("OCR image fixtures are missing", files.isNotEmpty())
        fun cut(src: ArgbImage, top: Int, height: Int): ArgbImage {
            val px = IntArray(src.width * height)
            for (y in 0 until height) System.arraycopy(src.pixels, (top + y) * src.width, px, y * src.width, src.width)
            return ArgbImage(src.width, height, px)
        }
        for (file in files) {
            val img = Fixtures.loadImage("ocr/images/${file.name}")
            val frameHeight = img.height / 2
            val first = cut(img, 0, frameHeight)
            val second = cut(img, frameHeight / 4, frameHeight)
            val oldFirst = OldRowMatch421.rows(first)
            val oldSecond = OldRowMatch421.rows(second)
            val newFirst = RowMatch.rows(first)
            val newSecond = RowMatch.rows(second)
            assertSameMatch(OldRowMatch421.match(oldFirst, oldSecond), RowMatch.match(newFirst, newSecond), file.name)
            assertSameMatch(
                OldRowMatch421.match(oldFirst, oldSecond, 24, 16),
                RowMatch.match(newFirst, newSecond, 24, 16),
                "${file.name} with bars",
            )
            checkPair(file.name, newFirst, newSecond)
        }
    }

    @Test
    fun aVoteThatCannotReachTheMinimumReturnsNothing() {
        val h = 200
        val aExact = LongArray(h) { 1_000L + it }
        val bExact = LongArray(h) { 5_000L + it }
        for (i in 0 until 5) bExact[i] = aExact[20 + i]
        val a = Rows(h, aExact, LongArray(h))
        val b = Rows(h, bExact, LongArray(h))
        assertNull(RowMatch.best(a, b, 0, h, 16, 70, exact = true))
        assertNull("the pruned scan abandons 5 of 180 rows too", OldRowMatch421.best(a, b, 0, h, 16, 70, exact = true))
    }

    @Test
    fun aCandidateThatCannotReachTheMinimumIsStillDropped() {
        val h = 240
        val aExact = LongArray(h) { 9_000L + it }
        val bExact = LongArray(h) { 3_000L + it }
        for (i in 0 until 4) bExact[i] = aExact[80 + i]
        val a = Rows(h, aExact, LongArray(h))
        val b = Rows(h, bExact, LongArray(h))
        assertNull(RowMatch.best(a, b, 0, h, 16, 70, exact = true))
    }

    @Test
    fun matchTimingIsPrinted() {
        val random = Random(11)
        val h = 2400
        val aExact = LongArray(h) { random.nextLong() }
        val bExact = LongArray(h) { random.nextLong() }
        val aCoarse = LongArray(h) { random.nextInt(1 shl 20).toLong() }
        val bCoarse = LongArray(h) { random.nextInt(1 shl 20).toLong() }
        val a = Rows(h, aExact, aCoarse)
        val nonMatching = Rows(h, bExact, bCoarse)

        val offset = 173
        val scrolledExact = LongArray(h) { if (it + offset < h) aExact[it + offset] else random.nextLong() }
        val scrolled = Rows(h, scrolledExact, LongArray(h) { 0L })

        repeat(3) {
            OldRowMatch421.match(a, nonMatching)
            RowMatch.match(a, nonMatching)
            OldRowMatch421.match(a, scrolled)
            RowMatch.match(a, scrolled)
        }
        fun time(old: Boolean, b: Rows): Long {
            val start = System.nanoTime()
            repeat(10) { if (old) OldRowMatch421.match(a, b) else RowMatch.match(a, b) }
            return (System.nanoTime() - start) / 10
        }
        repeat(2) {
            println(
                "RowMatch 2400 rows: non-matching old=${time(true, nonMatching) / 1000}us new=${time(false, nonMatching) / 1000}us; " +
                    "scrolled old=${time(true, scrolled) / 1000}us new=${time(false, scrolled) / 1000}us (not asserted)",
            )
        }
        assertSameMatch(OldRowMatch421.match(a, nonMatching), RowMatch.match(a, nonMatching), "timing non-matching")
        assertSameMatch(OldRowMatch421.match(a, scrolled), RowMatch.match(a, scrolled), "timing scrolled")
    }
}
