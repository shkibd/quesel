package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.IdentityHashMap

private val COVERING = FloatArray(20) { (it + 0.5f) / 20 } // covers the box: only the letter rules decide

class ScriptReadGateTest {
    private fun line(text: String, quad: Quad, confidence: Float = 0.99f) =
        TextLine(text, quad, confidence, COVERING)

    /** A wide line (target width grows with the aspect), placed clear of the others. */
    private fun quad(column: Int, width: Float, height: Float = 40f) =
        Quad(
            floatArrayOf(column * 400f, column * 400f + width, column * 400f + width, column * 400f),
            floatArrayOf(0f, 0f, height, height),
        )

    /** Canned readings per box and reader; records every box each reader is given, in call order. */
    private class Fake {
        val latin = ArrayList<Quad>()
        val cyrillic = ArrayList<Quad>()
        private val canned = IdentityHashMap<Quad, MutableMap<Boolean, TextLine>>()
        private val index = IdentityHashMap<Quad, Int>()

        fun boxes(quads: List<Quad>): Fake {
            quads.forEachIndexed { i, q -> index[q] = i }
            return this
        }

        fun answer(cyr: Boolean, quad: Quad, text: String, confidence: Float = 0.99f): Fake {
            canned.getOrPut(quad) { HashMap() }[cyr] = TextLine(text, quad, confidence, COVERING)
            return this
        }

        fun call(cyr: Boolean, boxes: List<Quad>): List<TextLine> {
            (if (cyr) cyrillic else latin).addAll(boxes)
            return boxes.mapNotNull { canned[it]?.get(cyr) }
        }

        fun calls(cyr: Boolean): List<Int> = (if (cyr) cyrillic else latin).map { index.getValue(it) }
    }

    @Test
    fun skipCyrillicTable() {
        val q = quad(0, 300f)
        assertTrue(ScriptReadGate.skipCyrillic(line("ŁABC", q, 0.96f)))
        assertTrue(ScriptReadGate.skipCyrillic(line("ABDF", q, 0.96f)))
        assertFalse(ScriptReadGate.skipCyrillic(line("ABCD", q, 0.99f)))
        for (text in listOf("HOPE", "CAPE", "PACE")) {
            assertFalse("$text is all look-alikes", ScriptReadGate.skipCyrillic(line(text, q, 0.99f)))
        }
        assertFalse(ScriptReadGate.skipCyrillic(line("ID 4", q, 0.99f)))
        assertFalse(ScriptReadGate.skipCyrillic(line("ŁÓD", q, 0.99f)))
        assertFalse(ScriptReadGate.skipCyrillic(line("ŚWIETLIK", q, 0.959f)))
        assertFalse(ScriptReadGate.skipCyrillic(line("ŁÓDŹ И МОСКВА", q, 0.99f)))
    }

    @Test
    fun rule1ReadsCyrillicOnlyWhereLatinCannotWin() {
        val quads = List(4) { quad(it, 300f - it * 10f) }
        val fake = Fake().boxes(quads)
            .answer(false, quads[0], "ŁABC")
            .answer(false, quads[1], "ABDF")
            .answer(false, quads[2], "HOPE")
            .answer(true, quads[2], "НОРЕ")
            .answer(true, quads[3], "ЩИ")

        val result = ScriptReadGate.read(quads) { cyr, boxes -> fake.call(cyr, boxes) }

        assertEquals(listOf(0, 1, 2, 3), fake.calls(false))
        assertEquals(listOf(2, 3), fake.calls(true))
        assertEquals(4, result.latinCalls)
        assertEquals(2, result.cyrillicCalls)
        assertEquals(listOf("ŁABC", "ABDF", "HOPE"), result.latin.map { it.text })
        assertEquals(listOf("НОРЕ", "ЩИ"), result.cyrillic.map { it.text })

        val merged = ScriptMerge.merge(listOf(Script.LATIN to result.latin, Script.CYRILLIC to result.cyrillic))
        assertEquals(listOf("ŁABC", "ABDF", "HOPE", "ЩИ"), merged.map { it.text })
        for (i in quads.indices) assertSame(quads[i], merged[i].quad)
    }

    @Test
    fun skipLatinTable() {
        val q = quad(0, 300f)
        // The brief's table lists «Москва» at 0.96 as a skip, but with the given constant only «в»
        // is outside CYRILLIC_LOOKALIKES: one letter short of two, so the Latin reader runs.
        assertFalse(ScriptReadGate.skipLatin(line("Москва", q, 0.96f)))
        assertTrue(ScriptReadGate.skipLatin(line("Привет", q, 0.96f)))
        assertFalse(ScriptReadGate.skipLatin(line("НОРЕ", q, 0.99f)))
        assertFalse(ScriptReadGate.skipLatin(line("ЩИ", q, 0.99f)))
        assertFalse(ScriptReadGate.skipLatin(line("Привет A", q, 0.99f)))
        assertFalse(ScriptReadGate.skipLatin(line("Привет", q, 0.959f)))
    }

    @Test
    fun rule2UpToFourBoxesReadsLikeRule1() {
        val quads = List(4) { quad(it, 300f - it * 10f) }
        val fake = Fake().boxes(quads)
            .answer(false, quads[0], "ŁABC")
            .answer(false, quads[1], "ABDF")
            .answer(false, quads[2], "HOPE")
            .answer(true, quads[2], "НОРЕ")
            .answer(true, quads[3], "ЩИ")

        val result = ScriptReadGate.read(quads) { cyr, boxes -> fake.call(cyr, boxes) }

        assertEquals(listOf(0, 1, 2, 3), fake.calls(false))
        assertEquals(listOf(2, 3), fake.calls(true))
        assertEquals(4, result.latinCalls)
        assertEquals(2, result.cyrillicCalls)
        assertEquals(listOf("ŁABC", "ABDF", "HOPE"), result.latin.map { it.text })
        assertEquals(listOf("НОРЕ", "ЩИ"), result.cyrillic.map { it.text })
        val merged = ScriptMerge.merge(listOf(Script.LATIN to result.latin, Script.CYRILLIC to result.cyrillic))
        assertEquals(listOf("ŁABC", "ABDF", "HOPE", "ЩИ"), merged.map { it.text })
    }

    @Test
    fun rule2FlipsARussianPageAfterTheProbe() {
        val quads = List(6) { quad(it, if (it < 4) 400f else 100f) }
        val fake = Fake().boxes(quads)
            .answer(true, quads[0], "Зарегистрировано", 0.98f)
            .answer(true, quads[1], "Приветствие", 0.98f)
            .answer(true, quads[2], "Документы", 0.98f)
            .answer(true, quads[3], "Информация", 0.98f)
            .answer(true, quads[4], "Программирование")
            .answer(true, quads[5], "САРЕ", 0.70f)
            .answer(false, quads[5], "CAPE", 1.0f)

        val result = ScriptReadGate.read(quads) { cyr, boxes -> fake.call(cyr, boxes) }

        assertEquals(listOf(0, 1, 2, 3, 5), fake.calls(false))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), fake.calls(true))
        assertEquals(5, result.latinCalls)
        assertEquals(6, result.cyrillicCalls)
        val merged = ScriptMerge.merge(listOf(Script.LATIN to result.latin, Script.CYRILLIC to result.cyrillic))
        assertEquals("CAPE", merged.first { it.quad === quads[5] }.text)
        assertEquals("Программирование", merged.first { it.quad === quads[4] }.text)
    }

    @Test
    fun rule2KeepsLatinFirstWhenAProbeBoxReadsLatin() {
        val quads = List(6) { quad(it, if (it < 4) 400f else 100f) }
        val fake = Fake().boxes(quads)
            .answer(false, quads[0], "ŁABC")
            .answer(true, quads[1], "Приветствие", 0.98f)
            .answer(true, quads[2], "Документы", 0.98f)
            .answer(true, quads[3], "Информация", 0.98f)
            .answer(false, quads[4], "Szybki")
            .answer(false, quads[5], "Kurs")

        val result = ScriptReadGate.read(quads) { cyr, boxes -> fake.call(cyr, boxes) }

        assertEquals(listOf(0, 1, 2, 3, 4, 5), fake.calls(false))
        assertEquals(listOf(1, 2, 3), fake.calls(true))
        assertEquals(6, result.latinCalls)
        assertEquals(3, result.cyrillicCalls)
    }

    @Test
    fun widthTiesProbeTheLowerDetectorIndex() {
        val quads = List(6) { quad(it, 300f) }
        val fake = Fake().boxes(quads)
            .answer(true, quads[0], "Зарегистрировано", 0.98f)
            .answer(true, quads[1], "Приветствие", 0.98f)
            .answer(true, quads[2], "Документы", 0.98f)
            .answer(true, quads[3], "Информация", 0.98f)
            .answer(true, quads[4], "Программирование")
            .answer(true, quads[5], "САРЕ", 0.70f)
            .answer(false, quads[5], "CAPE", 1.0f)

        val result = ScriptReadGate.read(quads) { cyr, boxes -> fake.call(cyr, boxes) }

        assertEquals(listOf(0, 1, 2, 3, 5), fake.calls(false))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), fake.calls(true))
        assertEquals(5, result.latinCalls)
        assertEquals(6, result.cyrillicCalls)
    }

    @Test
    fun rotatedBoxUsesItsLongSide() {
        // 100 x 200 is read as a rotated line: height >= 1.5 * width, aspect 2, width 48 * 2.
        assertEquals(96, PaddleRecognizer.recWidth(quad(0, 100f, 200f)))
        // The same aspect upright gives the same input width; dividing the other way would give 24.
        assertEquals(96, PaddleRecognizer.recWidth(quad(1, 200f, 100f)))
        assertEquals(48, PaddleRecognizer.recWidth(quad(2, 100f, 100f)))
    }

    @Test
    fun linesComeBackInDetectorOrderEvenWhenTheProbeIsLate() {
        val quads = List(6) { quad(it, if (it < 2) 60f else 300f) }
        val fake = Fake().boxes(quads)
            .answer(true, quads[2], "Приветствие", 0.98f)
            .answer(true, quads[3], "Документы", 0.98f)
            .answer(true, quads[4], "Информация", 0.98f)
            .answer(false, quads[5], "ŁABC")
            .answer(false, quads[0], "ABCD")
            .answer(true, quads[0], "Москва", 0.98f)
            .answer(false, quads[1], "ABCD")
            .answer(true, quads[1], "Привет", 0.98f)

        val result = ScriptReadGate.read(quads) { cyr, boxes -> fake.call(cyr, boxes) }

        // The probe (the four widest) is boxes 2-5; the call order is probe first, rest second.
        assertEquals(listOf(2, 3, 4, 5, 0, 1), fake.calls(false))
        assertEquals(listOf(2, 3, 4, 0, 1), fake.calls(true))
        assertEquals(6, result.latinCalls)
        assertEquals(5, result.cyrillicCalls)
        assertEquals(listOf(0, 1, 5), result.latin.map { quads.indexOf(it.quad) })
        assertEquals(listOf(0, 1, 2, 3, 4), result.cyrillic.map { quads.indexOf(it.quad) })
    }
}
