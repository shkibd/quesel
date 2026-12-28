package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The counter must answer exactly as the list expression it stands for. */
class BoxCounterTest {
    // A stand-in for RectF with the same equals/hashCode semantics (four floats).
    private data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)

    private fun listRule(text: String, boxes: List<Box?>): Boolean {
        val len = minOf(text.length, 3000)
        val kept = boxes.take(len).filterIndexed { i, r -> r != null && !text[i].isWhitespace() }
        return kept.size >= 2 && kept.distinct().size.let { it == 1 || it * 3 < kept.size }
    }

    private fun counterRule(text: String, boxes: List<Box?>): Boolean {
        val len = minOf(text.length, 3000)
        val counter = BoxCounter().apply { reset(len) }
        for (i in 0 until minOf(len, boxes.size)) {
            val box = boxes[i] ?: continue
            if (text[i].isWhitespace()) continue
            counter.add(box)
        }
        return counter.mostlyDuplicated()
    }

    @Test
    fun agreesWithTheListOnRandomNodes() {
        val random = Random(20261211)
        val pool = List(6) { k -> Box(k.toFloat(), 1f, 2f, 3f) }
        repeat(5000) {
            val n = random.nextInt(0, 41)
            val text = String(CharArray(n) { "ab \n\t"[random.nextInt(5)] })
            val boxes = List(n) { if (random.nextInt(4) == 0) null else pool[random.nextInt(pool.size)] }
            assertEquals("text=$text boxes=$boxes", listRule(text, boxes), counterRule(text, boxes))
        }
    }

    @Test
    fun stopsWhenTwoOfSixAreAlreadyDistinct() {
        val a = Box(0f, 0f, 1f, 1f)
        val b = Box(1f, 1f, 2f, 2f)
        val text = "ababab"
        val boxes = listOf(a, b, a, b, a, b)
        assertEquals(listRule(text, boxes), counterRule(text, boxes))
        assertFalse(counterRule(text, boxes))
    }

    @Test
    fun aShortWordWithOneBoxForAllItsLettersIsNotPlaced() {
        val row = Box(0f, 0f, 700f, 50f)
        assertTrue(counterRule("FAQ", listOf(row, row, row)))
        assertTrue(counterRule("OK", listOf(row, row)))
        assertFalse("one letter fills its box", counterRule("X", listOf(row)))
    }

    @Test
    fun ignoresBoxesThatCannotChangeTheAnswer() {
        val counter = BoxCounter().apply { reset(2) }
        repeat(10) { counter.add(Box(0f, 0f, 1f, 1f)) }
        counter.add(Box(5f, 5f, 6f, 6f))
        assertFalse(counter.mostlyDuplicated())
    }
}
