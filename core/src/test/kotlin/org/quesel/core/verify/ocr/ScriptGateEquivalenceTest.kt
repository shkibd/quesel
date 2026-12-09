package org.quesel.core.verify.ocr

import java.util.IdentityHashMap
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.ScriptReadGate
import org.quesel.core.ocr.TextLine

/** The allocation-free `ScriptReadGate` rewrite must decide exactly as the old code did. */
class ScriptGateEquivalenceTest {

    @Test
    fun coversMatchesTheBase() {
        val random = Random(11)
        repeat(3000) { round ->
            val positions = when (round % 4) {
                0 -> FloatArray(random.nextInt(12)) { random.nextFloat() }.also { it.sort() }
                1 -> FloatArray(random.nextInt(8)) { (random.nextFloat() - 0.2f) * 1.5f }
                2 -> FloatArray(random.nextInt(12)) { random.nextFloat() }.also { if (it.size > 2) it[it.size - 1] = Float.NaN }
                else -> FloatArray(random.nextInt(12)) { i -> (i + 0.5f) / 12f }
            }
            val expected = OldScriptGate.covers(positions)
            assertEquals("covers round $round", expected, ScriptReadGate.covers(positions))
            val gaps = FloatArray(positions.size)
            assertEquals("covers buffer round $round", expected, ScriptReadGate.covers(positions, gaps))
        }
    }

    @Test
    fun skipRulesMatchTheBase() {
        val random = Random(12)
        val texts = listOf("ŻÓŁĆ", "ABCD", "abcd", "ПРИВЕТ", "АВСЕ", "abcП", "część", "тест", "", "A", "Åbçd")
        repeat(3000) { round ->
            val text = texts[random.nextInt(texts.size)]
            val confidence = when (random.nextInt(4)) {
                0 -> 0.95f
                1 -> 0.99f
                else -> random.nextFloat()
            }
            val positions = when (round % 5) {
                0 -> FloatArray(0)
                1 -> floatArrayOf(0.5f)
                2 -> FloatArray(text.length.coerceAtLeast(2)) { i -> (i + 0.5f) / maxOf(2, text.length) }
                3 -> floatArrayOf(0.1f, 0.9f, 0.95f, 0.99f, 0.5f)
                else -> FloatArray(8) { i -> if (i < 7) i * 0.01f else 0.95f }
            }
            val line = TextLine(text, Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(0f, 0f, 10f, 10f)), confidence, positions)
            assertEquals("skipCyrillic round $round '$text'", OldScriptGate.skipCyrillic(line), ScriptReadGate.skipCyrillic(line))
            assertEquals("skipLatin round $round '$text'", OldScriptGate.skipLatin(line), ScriptReadGate.skipLatin(line))
        }
    }

    @Test
    fun readMatchesTheBaseCallForCall() {
        val random = Random(13)
        repeat(200) { round ->
            val quads = List(random.nextInt(11)) { i ->
                val width = 10f + (i * 17 + random.nextInt(30))
                val height = 10f + random.nextInt(20)
                val x = random.nextFloat() * 100f
                val y = i * 25f
                Quad(floatArrayOf(x, x + width, x + width, x), floatArrayOf(y, y, y + height, y + height))
            }
            val index = IdentityHashMap<Quad, Int>()
            quads.forEachIndexed { i, q -> index[q] = i }
            val reader = { cyrillic: Boolean, boxes: List<Quad> ->
                boxes.mapNotNull { q ->
                    val i = index[q] ?: error("unknown quad")
                    if (i % 9 == 8) return@mapNotNull null
                    lineFor(i, q, cyrillic)
                }
            }
            val expected = OldScriptGate.read(quads, reader)
            val actual = ScriptReadGate.read(quads, reader)
            assertSameLines(expected.latin, actual.latin, "round $round latin")
            assertSameLines(expected.cyrillic, actual.cyrillic, "round $round cyrillic")
            assertEquals("round $round latin calls", expected.latinCalls, actual.latinCalls)
            assertEquals("round $round cyrillic calls", expected.cyrillicCalls, actual.cyrillicCalls)
        }
    }

    private fun lineFor(index: Int, quad: Quad, cyrillic: Boolean): TextLine {
        val text = when (index % 6) {
            0 -> "ŻÓŁĆ"
            1 -> "ABCD"
            2 -> "abcd"
            3 -> "ПРИВЕТ"
            4 -> "АВСЕ"
            else -> if (cyrillic) "смесь" else "mixed"
        }
        val confidence = if (index % 4 == 0) 0.99f else 0.5f
        val positions = if (index % 3 == 0) FloatArray(6) { i -> (i + 0.5f) / 6f } else FloatArray(0)
        return TextLine(text, quad, confidence, positions)
    }

    private fun assertSameLines(expected: List<TextLine>, actual: List<TextLine>, what: String) {
        assertEquals("$what: count", expected.size, actual.size)
        for (i in expected.indices) {
            val a = expected[i]
            val b = actual[i]
            assertSame("$what: quad $i", a.quad, b.quad)
            assertEquals("$what: text $i", a.text, b.text)
            assertEquals("$what: confidence $i", a.confidence, b.confidence, 0f)
            assertTrue("$what: charPos $i", a.charPos.contentEquals(b.charPos))
        }
    }
}
