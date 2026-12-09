package org.quesel.core.verify.ocr

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine

/** The reading-order/grouping refactor must not change a line, a block or a block box. */
class TextLayoutEquivalenceTest {
    private val letters = "aAbBcC 123.,-•„”“\"'АБВабвąćęłńóśźżéü".toCharArray()

    private fun randomText(random: Random, max: Int): String =
        String(CharArray(random.nextInt(max + 1)) { letters[random.nextInt(letters.size)] })

    private fun charPos(random: Random, text: String): FloatArray =
        FloatArray(text.length) { i -> (i + random.nextFloat() * 0.8f) / maxOf(1, text.length) }

    private fun line(random: Random): TextLine {
        val text = randomText(random, 14)
        if (random.nextInt(4) == 0) {
            val w = random.nextFloat() * 160f + 2f
            val h = random.nextFloat() * 24f + 1f
            val x = random.nextFloat() * 320f
            val y = random.nextFloat() * 400f
            val a = Math.toRadians(random.nextDouble() * 40 - 20)
            val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
            val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
            val quad = Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c })
            return TextLine(text, quad, random.nextFloat(), charPos(random, text))
        }
        val x = random.nextFloat() * 300f
        val y = random.nextFloat() * 380f
        val w = random.nextFloat() * 160f + 2f
        val h = random.nextFloat() * 24f + 1f
        return TextLine(text, Quad(floatArrayOf(x, x + w, x + w, x), floatArrayOf(y, y, y + h, y + h)),
            random.nextFloat(), charPos(random, text))
    }

    private fun assertSameLines(expected: List<TextLine>, actual: List<TextLine>, what: String) {
        assertEquals("$what: count", expected.size, actual.size)
        for (i in expected.indices) {
            val a = expected[i]; val b = actual[i]
            assertEquals("$what: text $i", a.text, b.text)
            assertEquals("$what: conf $i", a.confidence, b.confidence, 0f)
            assertArrayEquals("$what: xs $i", a.quad.xs, b.quad.xs, 0f)
            assertArrayEquals("$what: ys $i", a.quad.ys, b.quad.ys, 0f)
            assertArrayEquals("$what: charPos $i", a.charPos, b.charPos, 0f)
        }
    }

    private fun assertSameBlocks(expected: List<TextBlock>, actual: List<TextBlock>, what: String) {
        assertEquals("$what: block count", expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("$what: block $i text", expected[i].text, actual[i].text)
            assertSameLines(expected[i].lines, actual[i].lines, "$what block $i")
            val box = actual[i].box()
            val old = BaseTextLayout.oldBox(expected[i].lines)
            assertEquals("$what: block $i angle", old.angle, box.angle, 0f)
            assertEquals("$what: block $i cx", old.cx, box.cx, 0f)
            assertEquals("$what: block $i cy", old.cy, box.cy, 0f)
            assertEquals("$what: block $i width", old.width, box.width, 0f)
            assertEquals("$what: block $i height", old.height, box.height, 0f)
        }
    }

    @Test
    fun groupBlocksMatchesTheBaseOnRandomInputs() {
        val random = Random(20261209)
        repeat(500) { round ->
            val lines = List(random.nextInt(21)) { line(random) }
            assertSameBlocks(BaseTextLayout.groupBlocks(lines), TextLayout.groupBlocks(lines), "blocks round $round")
        }
    }

    @Test
    fun readingOrderMatchesTheBaseOnRandomInputs() {
        val random = Random(20261210)
        repeat(200) { round ->
            val lines = List(random.nextInt(25)) { line(random) }
            assertSameLines(BaseTextLayout.readingOrder(lines), TextLayout.readingOrder(lines), "order round $round")
        }
    }

    @Test
    fun groupBlocksMatchesTheBaseOnSlantedRowsNearTheUprightThreshold() {
        // The angle threshold is the one piece of arithmetic the block grouping adds: sweep it.
        val random = Random(7)
        repeat(60) { round ->
            val degrees = -8.0 + round * 0.27
            val lines = List(6) { i ->
                val a = Math.toRadians(degrees)
                val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
                val w = 200f; val h = 20f
                val x = 40f + i * 15f * s; val y = 40f + i * 22f * c
                val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
                val text = randomText(random, 8)
                TextLine(text, Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c }),
                    0.9f, charPos(random, text))
            }
            assertSameBlocks(BaseTextLayout.groupBlocks(lines), TextLayout.groupBlocks(lines), "sweep $round")
        }
    }
}
