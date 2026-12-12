package org.quesel.core.verify.k2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.LineMerge
import org.quesel.core.ocr.TextLine
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/**
 * [LineMerge.merge] at 421d694 against the rewritten one: same lines, same order, same text,
 * and raw bits for every coordinate, confidence and character position.
 */
class VerifyLineMergeDifferentialTest {
    private fun assertSameLines(expected: List<TextLine>, actual: List<TextLine>, label: String) {
        assertEquals("$label: line count", expected.size, actual.size)
        for (i in expected.indices) {
            val a = expected[i]
            val b = actual[i]
            assertEquals("$label: line $i text", a.text, b.text)
            V2Support.assertFloatBits(a.confidence, b.confidence, "$label: line $i confidence")
            V2Support.assertFloatArrayBits(a.quad.xs, b.quad.xs, "$label: line $i quad xs")
            V2Support.assertFloatArrayBits(a.quad.ys, b.quad.ys, "$label: line $i quad ys")
            V2Support.assertFloatArrayBits(a.charPos, b.charPos, "$label: line $i charPos")
        }
    }

    private fun compare(lines: List<TextLine>, label: String): Int {
        val copy = lines.map { TextLine(it.text, Quad(it.quad.xs.copyOf(), it.quad.ys.copyOf()), it.confidence, it.charPos.copyOf()) }
        val before = V2Support.outcome { V2OldLineMerge.merge(copy) }
        val after = V2Support.outcome { LineMerge.merge(copy) }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            @Suppress("UNCHECKED_CAST")
            val oldLines = before.value as List<TextLine>
            @Suppress("UNCHECKED_CAST")
            val newLines = after.value as List<TextLine>
            assertSameLines(oldLines, newLines, label)
            return copy.size - oldLines.size
        }
        return 0
    }

    private fun uprightLine(text: String, x: Float, y: Float, width: Float, height: Float, confidence: Float = 0.9f): TextLine {
        val charPos = FloatArray(text.length) { i -> (i + 1f) / (text.length + 1f) }
        return TextLine(text, Quad(floatArrayOf(x, x + width, x + width, x), floatArrayOf(y, y, y + height, y + height)), confidence, charPos)
    }

    private fun slantedLine(text: String, x: Float, y: Float, width: Float, height: Float, angle: Float, confidence: Float = 0.9f): TextLine {
        val c = cos(angle)
        val s = sin(angle)
        val px = floatArrayOf(0f, width, width, 0f)
        val py = floatArrayOf(0f, 0f, height, height)
        val xs = FloatArray(4) { x + px[it] * c - py[it] * s }
        val ys = FloatArray(4) { y + px[it] * s + py[it] * c }
        return TextLine(text, Quad(xs, ys), confidence, FloatArray(text.length) { 0.5f })
    }

    @Test
    fun handPickedMergeCases() {
        compare(emptyList(), "empty")
        compare(listOf(uprightLine("one", 10f, 10f, 40f, 10f)), "single")
        compare(
            listOf(uprightLine("hello", 0f, 0f, 40f, 10f), uprightLine("lo world", 35f, 0f, 80f, 10f)),
            "overlap repeated suffix",
        )
        compare(
            listOf(uprightLine("hello", 0f, 0f, 40f, 10f), uprightLine("world", 50f, 0f, 40f, 10f)),
            "word gap",
        )
        compare(
            listOf(uprightLine("wide", 0f, 0f, 40f, 10f), uprightLine("column", 200f, 0f, 40f, 10f)),
            "column gap",
        )
        compare(
            listOf(uprightLine("same", 0f, 0f, 40f, 10f), uprightLine("same", 0f, 0f, 40f, 10f)),
            "duplicates",
        )
        compare(
            listOf(uprightLine("a", 10f, 10f, 40f, 10f), slantedLine("b", 10f, 40f, 40f, 10f, 0.2f)),
            "slanted kept",
        )
        compare(
            listOf(
                TextLine("v1", Quad(floatArrayOf(5f, 5f, 5f, 5f), floatArrayOf(0f, 20f, 20f, 0f)), 0.5f, floatArrayOf(0.5f, 0.5f)),
                TextLine("v2", Quad(floatArrayOf(5f, 5f, 5f, 5f), floatArrayOf(30f, 50f, 50f, 30f)), 0.5f, floatArrayOf(0.5f, 0.5f)),
            ),
            "vertical",
        )
        compare(
            listOf(uprightLine("", 0f, 0f, 20f, 10f), uprightLine("x", 25f, 0f, 20f, 10f)),
            "empty text",
        )
        compare(
            listOf(
                uprightLine("x", 0f, 0f, 20f, 0f),
                uprightLine("y", 25f, 0f, 20f, 10f),
            ),
            "zero height",
        )
        compare(
            listOf(
                TextLine("nan", Quad(floatArrayOf(0f, 40f, 40f, 0f), floatArrayOf(0f, 0f, 10f, 10f)), Float.NaN, floatArrayOf(0.1f, 0.2f, 0.3f)),
                TextLine("next", Quad(floatArrayOf(50f, 90f, 90f, 50f), floatArrayOf(0f, 0f, 10f, 10f)), 0.5f, floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f)),
            ),
            "NaN confidence",
        )
        compare(
            listOf(
                TextLine("abc", Quad(floatArrayOf(0f, 30f, 30f, 0f), floatArrayOf(0f, 0f, 10f, 10f)), 0.5f, floatArrayOf(0.1f)),
                TextLine("def", Quad(floatArrayOf(35f, 65f, 65f, 35f), floatArrayOf(0f, 0f, 10f, 10f)), 0.5f, FloatArray(0)),
            ),
            "short charPos",
        )
        compare(
            listOf(uprightLine("left", 100f, 0f, 40f, 10f),
                uprightLine("same-left-1", 100f, 20f, 40f, 10f),
                uprightLine("same-left-2", 100f, 40f, 40f, 10f),
                uprightLine("same-left-3", 100f, 60f, 40f, 10f)),
            "equal left edges",
        )
        // Exact threshold boundaries, where a strict comparison flips the decision.
        compare(
            listOf(uprightLine("a", 0f, 0f, 40f, 10f), uprightLine("b", 49.5f, 0f, 40f, 10f)),
            "gap exactly 0.95h",
        )
        compare(
            listOf(uprightLine("a", 0f, 0f, 40f, 10f), uprightLine("b", 34f, 0f, 40f, 10f)),
            "gap exactly -0.6h",
        )
        compare(
            listOf(uprightLine("a", 0f, 0f, 40f, 10f), uprightLine("b", 45f, 0f, 40f, 13.5f)),
            "height ratio exactly 1.35",
        )
        compare(
            listOf(uprightLine("a", 0f, 0f, 40f, 10f), uprightLine("b", 45f, 3f, 40f, 10f)),
            "centre shift exactly 0.3h",
        )
        val uprightBoundary = TextLine("edge", Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(0f, 1f, 11f, 10f)), 0.5f, FloatArray(4))
        val justSlanted = TextLine("edge2", Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(0f, 1.0001f, 11.0001f, 10f)), 0.5f, FloatArray(4))
        compare(listOf(uprightBoundary, uprightLine("next", 15f, 0f, 20f, 10f)), "upright boundary")
        compare(listOf(justSlanted, uprightLine("next", 15f, 0f, 20f, 10f)), "just past upright boundary")
    }

    @Test
    fun paragraphWithWordGaps() {
        val lines = ArrayList<TextLine>()
        for (row in 0 until 8) {
            val y = row * 14f
            lines.add(uprightLine("word one", 10f, y, 60f, 10f))
            lines.add(uprightLine("two three", 72f, y, 70f, 10f))
            lines.add(uprightLine("four", 150f, y, 40f, 10f))
        }
        compare(lines, "paragraph")
        compare(lines.reversed(), "paragraph reversed")
    }

    private val letters = "aAbBcC 123.,-•„”“\"'АБВабвąćęłńóśźżéü\u00e9\u0301".toCharArray()

    private fun randomText(random: Random, maxLength: Int): String {
        val length = random.nextInt(maxLength + 1)
        val sb = StringBuilder(length)
        repeat(length) {
            when (random.nextInt(12)) {
                0 -> sb.append('\uD83D').append('\uDE00')
                1 -> sb.append('\uD83D')
                2 -> sb.append('\uDE00')
                3 -> sb.append('\u4F8B')
                else -> sb.append(letters[random.nextInt(letters.size)])
            }
        }
        return sb.toString()
    }

    private fun randomLine(random: Random): TextLine {
        val text = randomText(random, 14)
        val confidence = if (random.nextInt(20) == 0) Float.NaN else random.nextFloat()
        val charPos = when (random.nextInt(10)) {
            0 -> FloatArray(0)
            1 -> FloatArray(text.length + 2) { random.nextFloat() }
            else -> FloatArray(text.length) { random.nextFloat() * 2f - 0.5f }
        }
        if (random.nextInt(4) == 0) {
            val width = random.nextFloat() * 160f - 20f
            val height = random.nextFloat() * 24f - 2f
            return slantedLine(text, random.nextFloat() * 320f - 20f, random.nextFloat() * 400f - 20f,
                width, height, (random.nextDouble() * 1.2 - 0.6).toFloat(), confidence)
        }
        val x = random.nextFloat() * 300f - 10f
        val y = random.nextFloat() * 380f - 10f
        val width = random.nextFloat() * 160f - 10f
        val height = random.nextFloat() * 24f - 2f
        val line = uprightLine(text, x, y, width, height, confidence)
        return TextLine(text, line.quad, confidence, charPos)
    }

    /** Rows of words with small gaps: the joinable path is hit often, not only by random boxes. */
    private fun paragraphLines(random: Random): List<TextLine> {
        val result = ArrayList<TextLine>()
        val rows = 1 + random.nextInt(4)
        for (row in 0 until rows) {
            val y = row * 14f + random.nextFloat() * 2f
            var x = random.nextFloat() * 20f
            repeat(1 + random.nextInt(4)) {
                val text = randomText(random, 6)
                val width = 20f + random.nextFloat() * 40f
                result += uprightLine(text, x, y, width, 10f + random.nextFloat() * 4f)
                x += width + random.nextFloat() * 10f
            }
        }
        return result.shuffled(random)
    }

    @Test
    fun seededRandomLinesMatchOld() {
        val random = Random(2026121214L)
        var mergedAway = 0
        repeat(10_000) { index ->
            val lines = if (index % 2 == 0) {
                paragraphLines(random)
            } else {
                val count = random.nextInt(16)
                List(count) { randomLine(random) }
            }
            mergedAway += compare(lines, "random merge #$index count=${lines.size}")
        }
        assertTrue("random lines merged only $mergedAway pieces; the comparison would be vacuous", mergedAway > 500)
    }
}
