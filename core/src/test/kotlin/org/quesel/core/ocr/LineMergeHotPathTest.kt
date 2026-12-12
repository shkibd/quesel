package org.quesel.core.ocr

import java.util.Random
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 4.10.2: removed flags instead of removeAt(0) and a difference array instead of the per-x
 * rescan must produce the same merged lines as 421d694 ([OldLineMerge421]).
 */
class LineMergeHotPathTest {
    private val letters = "aAbBcC 123.,-•„”“\"'АБВабвąćęłńóśźżéü".toCharArray()

    private fun randomText(random: Random, max: Int): String =
        String(CharArray(random.nextInt(max + 1)) { letters[random.nextInt(letters.size)] })

    private fun randomCharPos(random: Random, text: String): FloatArray =
        FloatArray(text.length) { i -> (i + random.nextFloat() * 0.8f) / max(1, text.length) }

    private fun line(random: Random): TextLine {
        val text = randomText(random, 14)
        return if (random.nextInt(4) == 0) {
            val w = random.nextFloat() * 160f + 2f
            val h = random.nextFloat() * 24f + 1f
            val x = random.nextFloat() * 320f
            val y = random.nextFloat() * 400f
            val a = Math.toRadians(random.nextDouble() * 40 - 20)
            val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
            val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
            TextLine(text, Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c }),
                random.nextFloat(), randomCharPos(random, text))
        } else {
            val x = random.nextFloat() * 300f
            val y = random.nextFloat() * 380f
            val w = random.nextFloat() * 160f + 2f
            val h = random.nextFloat() * 24f + 1f
            TextLine(text, Quad(floatArrayOf(x, x + w, x + w, x), floatArrayOf(y, y, y + h, y + h)),
                random.nextFloat(), randomCharPos(random, text))
        }
    }

    private fun assertSameLines(expected: List<TextLine>, actual: List<TextLine>, what: String) {
        assertEquals("$what: line count", expected.size, actual.size)
        for (i in expected.indices) {
            val a = expected[i]; val b = actual[i]
            assertEquals("$what: text $i", a.text, b.text)
            assertEquals("$what: confidence $i", a.confidence, b.confidence, 0f)
            assertEquals("$what: xs $i", a.quad.xs.toList(), b.quad.xs.toList())
            assertEquals("$what: ys $i", a.quad.ys.toList(), b.quad.ys.toList())
            assertEquals("$what: charPos $i", a.charPos.toList(), b.charPos.toList())
        }
    }

    @Test
    fun mergedLinesMatchTheOldImplementation() {
        val random = Random(20261211)
        repeat(500) { round ->
            val lines = List(random.nextInt(25)) { line(random) }
            assertSameLines(OldLineMerge421.merge(lines), LineMerge.merge(lines), "round $round")
        }
    }

    @Test
    fun denseColumnsAndTableRowsMatchTheOldImplementation() {
        val random = Random(99)
        repeat(100) { round ->
            // Many aligned fragments in a grid: the corridor test sees lots of crossings.
            val lines = ArrayList<TextLine>()
            for (row in 0 until 12) {
                for (column in 0 until 6) {
                    val x = column * 70f + random.nextFloat() * 4f
                    val y = row * 30f + random.nextFloat() * 3f
                    val w = 40f + random.nextFloat() * 20f
                    val h = 14f + random.nextFloat() * 4f
                    val text = randomText(random, 6)
                    lines.add(TextLine(text, Quad(floatArrayOf(x, x + w, x + w, x), floatArrayOf(y, y, y + h, y + h)),
                        random.nextFloat(), randomCharPos(random, text)))
                }
            }
            assertSameLines(OldLineMerge421.merge(lines), LineMerge.merge(lines), "grid $round")
        }
    }

    @Test
    fun mergeTimingIsPrinted() {
        val random = Random(3)
        val lines = List(400) { line(random) }
        repeat(20) {
            OldLineMerge421.merge(lines)
            LineMerge.merge(lines)
        }
        fun time(old: Boolean): Long {
            var best = Long.MAX_VALUE
            repeat(5) {
                val start = System.nanoTime()
                repeat(100) { if (old) OldLineMerge421.merge(lines) else LineMerge.merge(lines) }
                best = minOf(best, System.nanoTime() - start)
            }
            return best
        }
        val oldNanos = time(true)
        val newNanos = time(false)
        println("LineMerge 400 pieces: old=${oldNanos / 100_000.0} us new=${newNanos / 100_000.0} us per merge (not asserted)")
        assertSameLines(OldLineMerge421.merge(lines), LineMerge.merge(lines), "timing input")
    }
}
