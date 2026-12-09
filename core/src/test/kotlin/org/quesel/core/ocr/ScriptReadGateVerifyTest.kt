package org.quesel.core.ocr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent verification of [ScriptReadGate] against the written rules. Every expectation here
 * is derived from the rule text, not from the implementer's own tests.
 */
private val COVERING = FloatArray(20) { (it + 0.5f) / 20 } // covers the box: only the letter rules decide

class ScriptReadGateVerifyTest {
    // ------------------------------------------------------------------ fixtures
    /** Axis-aligned rectangle, clockwise from its top-left corner. */
    private fun rect(w: Float, h: Float, x: Float = 0f, y: Float = 0f) = Quad(
        floatArrayOf(x, x + w, x + w, x),
        floatArrayOf(y, y, y + h, y + h),
    )
    /** A 300 x 20 rectangle turned by 37 degrees: its long edges still measure 300. */
    private fun slanted() = Quad(
        floatArrayOf(50f, 230f, 214f, 34f),
        floatArrayOf(50f, 290f, 302f, 62f),
    )
    private fun line(q: Quad, text: String, conf: Float = 0.99f) = TextLine(text, q, conf, COVERING)
    private class Call(val cyrillic: Boolean, val boxes: List<Quad>)
    private class FakeReader(
        val latin: Map<Quad, TextLine> = emptyMap(),
        val cyrillic: Map<Quad, TextLine> = emptyMap(),
        val reverse: Boolean = false,
    ) {
        val calls = ArrayList<Call>()
        fun read(cyrillic: Boolean, boxes: List<Quad>): List<TextLine> {
            check(boxes.isNotEmpty()) { "read called with an empty list" }
            calls.add(Call(cyrillic, boxes.toList()))
            val found = boxes.mapNotNull { (if (cyrillic) this.cyrillic else latin)[it] }
            return if (reverse) found.reversed() else found
        }
    }
    private fun assertCalls(f: FakeReader, vararg expected: Pair<Boolean, List<Quad>>) {
        assertEquals("number of reader calls", expected.size, f.calls.size)
        for (i in expected.indices) {
            assertEquals("call $i reader", expected[i].first, f.calls[i].cyrillic)
            assertEquals("call $i boxes", expected[i].second, f.calls[i].boxes)
        }
    }
    private fun texts(lines: List<TextLine>) = lines.map { it.text }
    private fun boxes(lines: List<TextLine>) = lines.map { it.quad }
    private fun fiveEqual() = List(5) { i -> rect(1000f, 100f, x = i * 1100f) }
    // ------------------------------------------------- constants and skipCyrillic
    @Test
    fun theThreeCharacterSetsMatchTheRules() {
        assertEquals("ĄĆĘŁŃÓŚŹŻąćęłńóśźżÁČĎÉĚÍŇŘŠŤÚŮÝŽáčďéěíňřšťúůýž", ScriptReadGate.MARKED)
        assertEquals("ABCEHKMOPTXYIJSaecopxyikjs", ScriptReadGate.LATIN_LOOKALIKES)
        assertEquals("АВСЕНКМОРТХУІЈЅаесорхуікјѕ", ScriptReadGate.CYRILLIC_LOOKALIKES)
    }
    @Test
    fun skipCyrillicConfidenceIsInclusiveAt096() {
        val q = rect(100f, 20f)
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "ABCDZ", 0.96f)))
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ABCDZ", Math.nextDown(0.96f))))
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ABCDZ", 0.95f)))
    }
    @Test
    fun skipCyrillicNeedsFourLettersAllLatin() {
        val q = rect(100f, 20f)
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "ADXZ")))       // four letters; D and Z count
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ADZ")))       // three letters, otherwise enough
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ABCDЖ")))     // one Cyrillic letter blocks
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ABCDА")))     // Cyrillic А, not Latin A
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ABCDα")))     // Greek letter blocks
    }
    @Test
    fun skipCyrillicNeedsMarkedLetterOrTwoNonLookalikes() {
        val q = rect(100f, 20f)
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "ABDZ")))   // exactly two: D and Z
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ABDX")))  // exactly one: D
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "ABCE")))  // none
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "ABCĄ")))   // marked Ą, only one non-look-alike
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "abcą")))   // marked lowercase
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "DDAB")))   // repeated D counted twice
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "DDAA")))
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "AAAA")))
        assertTrue(ScriptReadGate.skipCyrillic(line(q, "A1B!D2Z?")))  // digits/punctuation ignored
        assertFalse(ScriptReadGate.skipCyrillic(line(q, "A1B!D2?"))) // only three letters
    }
    // ----------------------------------------------------- skipLatin
    @Test
    fun skipLatinConfidenceIsInclusiveAt096() {
        val q = rect(100f, 20f)
        assertTrue(ScriptReadGate.skipLatin(line(q, "АВДЖ", 0.96f)))
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВДЖ", Math.nextDown(0.96f))))
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВДЖ", 0.95f)))
    }
    @Test
    fun skipLatinNeedsFourCyrillicLettersAndTwoNonLookalikes() {
        val q = rect(100f, 20f)
        assertTrue(ScriptReadGate.skipLatin(line(q, "АВДЖ")))    // four letters; Д and Ж count
        assertFalse(ScriptReadGate.skipLatin(line(q, "АДЖ")))    // three letters, otherwise enough
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВСД")))   // only Д is not a look-alike
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВСЕ")))   // all look-alikes
        assertTrue(ScriptReadGate.skipLatin(line(q, "ДДАВ")))    // repeated Д counted twice
        assertFalse(ScriptReadGate.skipLatin(line(q, "АААА")))
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВДЖA")))  // one Latin A blocks the skip
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВДĄ")))   // a marked Latin letter blocks it
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВДЖα")))  // another script blocks it
        assertTrue(ScriptReadGate.skipLatin(line(q, "АВДЖ1!")))  // digits/punctuation ignored
        assertFalse(ScriptReadGate.skipLatin(line(q, "АВД1!")))  // only three letters
        assertFalse(ScriptReadGate.skipLatin(line(q, "1234")))   // no letters at all
    }
    // ----------------------------------------------------- recWidth
    @Test
    fun recWidthFollowsThePlanGeometry() {
        assertEquals(48, PaddleRecognizer.recWidth(rect(100f, 100f)))
        assertEquals(720, PaddleRecognizer.recWidth(rect(300f, 20f)))
        assertEquals(720, PaddleRecognizer.recWidth(rect(20f, 300f)))   // tall: rotated, aspect 15
        assertEquals(720, PaddleRecognizer.recWidth(slanted()))         // turned 300 x 20
        assertEquals(72, PaddleRecognizer.recWidth(rect(20f, 30f)))     // rotated exactly at 1.5x
        assertEquals(34, PaddleRecognizer.recWidth(rect(20f, 29f)))     // just below, not rotated
        assertEquals(3200, PaddleRecognizer.recWidth(rect(4000f, 40f))) // 48*100 capped
        assertEquals(3200, PaddleRecognizer.recWidth(rect(1000f, 10f))) // 48*100 capped
        assertEquals(44, PaddleRecognizer.recWidth(rect(100f, 110f)))   // ceil(48 * 100/110)
    }
    // ----------------------------------------------------- Rule 1
    @Test
    fun emptyInputDoesNotCallTheReader() {
        val f = FakeReader()
        val r = ScriptReadGate.read(emptyList(), f::read)
        assertEquals(0, f.calls.size)
        assertTrue(r.latin.isEmpty())
        assertTrue(r.cyrillic.isEmpty())
    }
    @Test
    fun ruleOneReadsLatinFirstThenOnlyBoxesWithoutAQualifyingLine() {
        val q0 = rect(300f, 20f)
        val q1 = rect(300f, 20f)
        val q2 = rect(300f, 20f)
        val f = FakeReader(
            latin = mapOf(
                q0 to line(q0, "ABCDZ", 1f), // D and Z are not look-alikes: skip
                q1 to line(q1, "ABD", 1f),   // three letters: no skip
                // q2: no Latin line at all
            ),
            cyrillic = mapOf(
                q0 to line(q0, "нельзя"), // must never be asked
                q1 to line(q1, "Привет", 0.9f),
                q2 to line(q2, "Мир", 0.9f),
            ),
        )
        val r = ScriptReadGate.read(listOf(q0, q1, q2), f::read)
        assertCalls(f, false to listOf(q0, q1, q2), true to listOf(q1, q2))
        assertEquals(listOf("ABCDZ", "ABD"), texts(r.latin))
        assertEquals(listOf("Привет", "Мир"), texts(r.cyrillic))
        assertEquals(listOf(q0, q1), boxes(r.latin))
        assertEquals(listOf(q1, q2), boxes(r.cyrillic))
    }
    @Test
    fun returnedListsAreInDetectorOrderEvenWhenReadersReturnOtherOrders() {
        val q0 = rect(300f, 20f)
        val q1 = rect(300f, 20f)
        val q2 = rect(300f, 20f)
        val q3 = rect(300f, 20f)
        val f = FakeReader(
            latin = mapOf(
                q0 to line(q0, "ABCDZ"), q1 to line(q1, "AB"),
                q2 to line(q2, "CD"), q3 to line(q3, "EFGĄ"),
            ),
            cyrillic = mapOf(q1 to line(q1, "Мир"), q2 to line(q2, "Дом")),
            reverse = true,
        )
        val r = ScriptReadGate.read(listOf(q0, q1, q2, q3), f::read)
        assertCalls(f, false to listOf(q0, q1, q2, q3), true to listOf(q1, q2))
        assertEquals(listOf(q0, q1, q2, q3), boxes(r.latin))
        assertEquals(listOf(q1, q2), boxes(r.cyrillic))
        assertEquals(listOf("ABCDZ", "AB", "CD", "EFGĄ"), texts(r.latin))
        assertEquals(listOf("Мир", "Дом"), texts(r.cyrillic))
    }
    // ----------------------------------------------------- probe selection
    @Test
    fun probeCoversTheWholePageForOneToFourBoxes() {
        for (n in 1..4) {
            val qs = List(n) { i -> rect(100f + i * 10f, 20f, x = i * 200f) }
            val f = FakeReader()
            ScriptReadGate.read(qs, f::read)
            assertCalls(f, false to qs, true to qs)
        }
    }
    @Test
    fun fourBoxPageRunsRuleOneOnlyEvenWhenEveryProbeLineMergesCyrillic() {
        val qs = List(4) { i -> rect(1000f, 100f, x = i * 1100f) }
        val f = FakeReader(
            latin = qs.associateWith { line(it, "12", 0.9f) },
            cyrillic = qs.associateWith { line(it, "Привет", 0.99f) },
        )
        val r = ScriptReadGate.read(qs, f::read)
        assertCalls(f, false to qs, true to qs) // no rest, so no flip stage
        assertEquals(List(4) { "Привет" }, texts(r.cyrillic))
    }
    @Test
    fun probeIsTheFourWidestWithTiesBrokenByDetectorIndex() {
        val q0 = rect(4000f, 40f) // 3200, capped
        val q1 = rect(4000f, 40f) // 3200
        val q2 = rect(4000f, 40f) // 3200
        val q3 = rect(20f, 300f)  // 720, rotated
        val q4 = slanted()        // 720, turned
        val qs = listOf(q0, q1, q2, q3, q4)
        val f = FakeReader()
        ScriptReadGate.read(qs, f::read)
        assertCalls(
            f,
            false to listOf(q0, q1, q2, q3), // q4 ties q3 at 720 but has the higher index
            true to listOf(q0, q1, q2, q3),
            false to listOf(q4),
            true to listOf(q4),
        )
    }
    @Test
    fun probeAndRestAreEachReadInDetectorOrder() {
        val q0 = rect(400f, 20f)   // 960
        val q1 = rect(5000f, 40f)  // 3200
        val q2 = rect(1000f, 10f)  // 3200
        val q3 = rect(100f, 100f)  // 48
        val q4 = rect(500f, 20f)   // 1200
        val q5 = rect(1000f, 100f) // 480
        val qs = listOf(q0, q1, q2, q3, q4, q5)
        val f = FakeReader()
        ScriptReadGate.read(qs, f::read)
        assertCalls(
            f,
            false to listOf(q0, q1, q2, q4), // four widest, back in detector order
            true to listOf(q0, q1, q2, q4),
            false to listOf(q3, q5),
            true to listOf(q3, q5),
        )
    }
    // ----------------------------------------------------- Rule 2 probe vote
    @Test
    fun threeCyrillicProbeWinsAndNoLatinWinFlipTheRest() {
        val (q0, q1, q2, q3, q4) = fiveEqual()
        val f = FakeReader(
            latin = mapOf(
                q0 to line(q0, "12", 0.9f), q1 to line(q1, "12", 0.9f), q2 to line(q2, "12", 0.9f),
                q3 to line(q3, "56", 0.9f), // no letters: counts for neither
                q4 to line(q4, "SHOULD NOT BE READ", 0.9f),
            ),
            cyrillic = mapOf(
                q0 to line(q0, "Привет", 0.99f), q1 to line(q1, "Привет", 0.99f),
                q2 to line(q2, "Привет", 0.99f), q3 to line(q3, "78", 0.9f),
                q4 to line(q4, "Привет", 0.99f), // skipLatin: no Latin pass
            ),
        )
        val r = ScriptReadGate.read(listOf(q0, q1, q2, q3, q4), f::read)
        assertCalls(
            f,
            false to listOf(q0, q1, q2, q3),
            true to listOf(q0, q1, q2, q3),
            true to listOf(q4), // flipped: Cyrillic first, then skipLatin stops Latin
        )
        assertEquals(listOf("12", "12", "12", "56"), texts(r.latin))
        assertEquals(listOf("Привет", "Привет", "Привет", "78", "Привет"), texts(r.cyrillic))
    }
    @Test
    fun fourCyrillicProbeWinsAlsoFlipTheRest() {
        val (q0, q1, q2, q3, q4) = fiveEqual()
        val f = FakeReader(
            latin = (listOf(q0, q1, q2, q3).associateWith { line(it, "12", 0.9f) }) + (q4 to line(q4, "x", 0.9f)),
            cyrillic = (listOf(q0, q1, q2, q3).associateWith { line(it, "Привет", 0.99f) }) + (q4 to line(q4, "Привет", 0.99f)),
        )
        val r = ScriptReadGate.read(listOf(q0, q1, q2, q3, q4), f::read)
        assertCalls(
            f,
            false to listOf(q0, q1, q2, q3),
            true to listOf(q0, q1, q2, q3),
            true to listOf(q4),
        )
        assertEquals(listOf("12", "12", "12", "12"), texts(r.latin))
        assertEquals(List(5) { "Привет" }, texts(r.cyrillic))
    }
    @Test
    fun twoCyrillicProbeWinsDoNotFlipTheRest() {
        val (q0, q1, q2, q3, q4) = fiveEqual()
        val f = FakeReader(
            latin = mapOf(
                q0 to line(q0, "12", 0.9f), q1 to line(q1, "12", 0.9f),
                q2 to line(q2, "56", 0.9f), q3 to line(q3, "78", 0.9f),
                q4 to line(q4, "AB", 0.5f),
            ),
            cyrillic = mapOf(
                q0 to line(q0, "Привет", 0.99f), q1 to line(q1, "Привет", 0.99f),
                q2 to line(q2, "34", 0.9f), q3 to line(q3, "80", 0.9f),
                q4 to line(q4, "Мир", 0.9f),
            ),
        )
        val r = ScriptReadGate.read(listOf(q0, q1, q2, q3, q4), f::read)
        assertCalls(
            f,
            false to listOf(q0, q1, q2, q3),
            true to listOf(q0, q1, q2, q3),
            false to listOf(q4), // not flipped: Rule 1 on the rest
            true to listOf(q4),
        )
        assertEquals(listOf("12", "12", "56", "78", "AB"), texts(r.latin))
        assertEquals(listOf("Привет", "Привет", "34", "80", "Мир"), texts(r.cyrillic))
    }
    @Test
    fun oneLatinProbeWinBlocksTheFlipEvenWithThreeCyrillicWins() {
        val (q0, q1, q2, q3, q4) = fiveEqual()
        val f = FakeReader(
            latin = mapOf(
                q0 to line(q0, "12", 0.9f), q1 to line(q1, "12", 0.9f), q2 to line(q2, "12", 0.9f),
                q3 to line(q3, "ABCD", 0.99f), // wins the merge, and does not satisfy skipCyrillic
                q4 to line(q4, "AB", 0.5f),
            ),
            cyrillic = mapOf(
                q0 to line(q0, "Привет", 0.99f), q1 to line(q1, "Привет", 0.99f),
                q2 to line(q2, "Привет", 0.99f), q3 to line(q3, "34", 0.9f),
                q4 to line(q4, "Мир", 0.9f),
            ),
        )
        val r = ScriptReadGate.read(listOf(q0, q1, q2, q3, q4), f::read)
        assertCalls(
            f,
            false to listOf(q0, q1, q2, q3),
            true to listOf(q0, q1, q2, q3),
            false to listOf(q4), // latWins == 1, so no flip
            true to listOf(q4),
        )
        assertEquals(listOf("12", "12", "12", "ABCD", "AB"), texts(r.latin))
        assertEquals(listOf("Привет", "Привет", "Привет", "34", "Мир"), texts(r.cyrillic))
    }
    // ----------------------------------------------------- Rule 2 stage 2
    @Test
    fun flippedRestReadsCyrillicFirstThenSkipsLatinOnQualifyingLinesOnly() {
        val qs = List(7) { i -> rect(1000f, 100f, x = i * 1100f) }
        val latin = HashMap<Quad, TextLine>()
        val cyr = HashMap<Quad, TextLine>()
        for (i in 0..3) {
            latin[qs[i]] = line(qs[i], "12", 0.9f)
            cyr[qs[i]] = line(qs[i], "Привет", 0.99f)
        }
        cyr[qs[4]] = line(qs[4], "Привет", 0.99f) // skipLatin holds: no Latin pass
        latin[qs[4]] = line(qs[4], "SHOULD NOT BE READ", 0.9f)
        cyr[qs[5]] = line(qs[5], "АВСЕ", 0.99f) // only look-alikes: Latin must read
        latin[qs[5]] = line(qs[5], "word", 0.9f)
        latin[qs[6]] = line(qs[6], "XYZ", 0.9f) // no Cyrillic line: Latin must read
        val f = FakeReader(latin, cyr, reverse = true)
        val r = ScriptReadGate.read(qs, f::read)
        assertCalls(
            f,
            false to qs.subList(0, 4),
            true to qs.subList(0, 4),
            true to qs.subList(4, 7),
            false to listOf(qs[5], qs[6]),
        )
        assertEquals(listOf("12", "12", "12", "12", "word", "XYZ"), texts(r.latin))
        assertEquals(listOf(qs[0], qs[1], qs[2], qs[3], qs[5], qs[6]), boxes(r.latin))
        assertEquals(listOf("Привет", "Привет", "Привет", "Привет", "Привет", "АВСЕ"), texts(r.cyrillic))
        assertEquals(listOf(qs[0], qs[1], qs[2], qs[3], qs[4], qs[5]), boxes(r.cyrillic))
    }
    @Test
    fun restIsReadByRuleOneWhenTheProbeDoesNotFlip() {
        val qs = List(6) { i -> rect(1000f, 100f, x = i * 1100f) }
        val f = FakeReader(
            latin = mapOf(
                qs[0] to line(qs[0], "12", 0.9f), qs[1] to line(qs[1], "12", 0.9f),
                qs[2] to line(qs[2], "56", 0.9f), qs[3] to line(qs[3], "78", 0.9f),
                qs[4] to line(qs[4], "ABCDZ", 0.99f), // qualifying: Cyrillic skipped
                qs[5] to line(qs[5], "AB", 0.9f),      // not qualifying
            ),
            cyrillic = mapOf(
                qs[0] to line(qs[0], "Привет", 0.99f), qs[1] to line(qs[1], "Привет", 0.99f),
                qs[2] to line(qs[2], "34", 0.9f), qs[3] to line(qs[3], "80", 0.9f),
                qs[4] to line(qs[4], "Не читать", 0.9f),
                qs[5] to line(qs[5], "Мир", 0.9f),
            ),
        )
        val r = ScriptReadGate.read(qs, f::read)
        assertCalls(
            f,
            false to qs.subList(0, 4),
            true to qs.subList(0, 4),
            false to qs.subList(4, 6),
            true to listOf(qs[5]),
        )
        assertEquals(listOf("12", "12", "56", "78", "ABCDZ", "AB"), texts(r.latin))
        assertEquals(listOf("Привет", "Привет", "34", "80", "Мир"), texts(r.cyrillic))
        assertEquals(listOf(qs[0], qs[1], qs[2], qs[3], qs[5]), boxes(r.cyrillic))
    }

    @Test
    fun probeAppliesRuleOneBeforeTheVoteSoASkippedBoxCountsAsLatin() {
        val (q0, q1, q2, q3, q4) = fiveEqual()
        val latin = listOf(q0, q1, q2, q3).associateWith { line(it, "12", 0.9f) } + (q0 to line(q0, "ABCDZ", 0.99f)) + (q4 to line(q4, "AB", 0.5f))
        val cyr = listOf(q0, q1, q2, q3).associateWith { line(it, "Привет", 0.99f) } + (q4 to line(q4, "Мир", 0.9f))
        val f = FakeReader(latin, cyr)
        val r = ScriptReadGate.read(listOf(q0, q1, q2, q3, q4), f::read)
        assertCalls(f, false to listOf(q0, q1, q2, q3), true to listOf(q1, q2, q3), false to listOf(q4), true to listOf(q4))
        assertEquals(listOf("Привет", "Привет", "Привет", "Мир"), texts(r.cyrillic))
    }
}
