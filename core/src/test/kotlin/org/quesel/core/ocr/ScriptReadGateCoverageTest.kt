package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The coverage check that keeps the reader rules from dropping text a reader left blank. */
class ScriptReadGateCoverageTest {
    private val quad = Quad(floatArrayOf(0f, 600f, 600f, 0f), floatArrayOf(0f, 0f, 40f, 40f))

    /** Centres of single-frame CTC runs at [frames] out of [steps]: how PaddleRecognizer places them. */
    private fun frames(steps: Int, vararg frames: Int) = FloatArray(frames.size) { (frames[it] + 0.5f) / steps }

    /**
     * Measured on a Snapdragon 460, 1280 px: the Latin reader emitted nothing over "ПЕРЕВОД"
     * (frames 0-22 blank) and read the rest at 0.978. The letter rules alone skip the Cyrillic
     * reader, which would have read the word.
     */
    private val perevod = TextLine(
        " z czeskiego", quad, 0.977881f,
        frames(50, 23, 25, 27, 29, 31, 33, 36, 38, 41, 42, 45, 48),
    )

    @Test
    fun aBlankStartKeepsTheCyrillicReader() {
        assertFalse(ScriptReadGate.covers(perevod.charPos))
        assertFalse(ScriptReadGate.skipCyrillic(perevod))
        val covered = TextLine(perevod.text, quad, perevod.confidence, frames(50, 2, 6, 10, 14, 18, 22, 25, 29, 33, 37, 41, 45, 48))
        assertTrue(ScriptReadGate.skipCyrillic(covered))
    }

    @Test
    fun aBlankStretchInsideTheLineKeepsTheOtherReader() {
        // A Karelian line measured on the same phone: characters about 0.025 apart and one
        // 0.1196 gap where four Cyrillic letters of "люд-карел" were lost.
        val before = FloatArray(16) { 0.02f + 0.025f * it }
        val after = FloatArray(16) { before.last() + 0.1196f + 0.025f * it }
        val positions = before + after
        assertFalse(ScriptReadGate.covers(positions))
        assertFalse(ScriptReadGate.skipCyrillic(TextLine("Karjalan tazavaldu", quad, 0.99f, positions)))
        assertFalse(ScriptReadGate.skipLatin(TextLine("Карьяланская", quad, 0.99f, positions)))
    }

    @Test
    fun aShortLabelCovers() {
        // "Settings": eight characters, more than 0.10 apart, but evenly spaced.
        val positions = FloatArray(8) { 0.0625f + 0.125f * it }
        assertTrue(ScriptReadGate.covers(positions))
        assertTrue(ScriptReadGate.skipCyrillic(TextLine("Settings", quad, 0.99f, positions)))
    }

    /** Characters [step] apart from [step]/2, with one blank stretch of [gap] after the middle. */
    private fun line(step: Float, gap: Float): FloatArray {
        val out = ArrayList<Float>()
        var p = step / 2
        while (p < 0.5f) { out += p; p += step }
        p = out.last() + gap
        while (p < 1f) { out += p; p += step }
        return out.toFloatArray()
    }

    @Test
    fun theLimitIsTheLargerOfTheFloorAndThreeSpacings() {
        // Spacing 0.02: the 0.10 floor applies.
        assertTrue(ScriptReadGate.covers(line(0.02f, 0.09f)))
        assertFalse(ScriptReadGate.covers(line(0.02f, 0.12f)))
        // Spacing 0.05: three spacings (0.15) apply.
        assertTrue(ScriptReadGate.covers(line(0.05f, 0.14f)))
        assertFalse(ScriptReadGate.covers(line(0.05f, 0.17f)))
    }

    @Test
    fun brokenPositionsNeverCover() {
        assertFalse(ScriptReadGate.covers(FloatArray(0)))
        assertFalse(ScriptReadGate.covers(floatArrayOf(0.5f)))
        assertFalse(ScriptReadGate.covers(floatArrayOf(0.05f, 0.5f, 0.45f, 0.95f)))
        assertFalse(ScriptReadGate.covers(floatArrayOf(0.05f, Float.NaN, 0.95f)))
        assertFalse(ScriptReadGate.covers(floatArrayOf(-0.01f, 0.05f, 0.95f)))
        assertFalse(ScriptReadGate.covers(floatArrayOf(0.05f, 0.95f, 1.01f)))
    }

    @Test
    fun theGateReadsAnUncoveredBoxWithBothReaders() {
        val boxes = listOf(quad)
        var cyrillicBoxes = 0
        val result = ScriptReadGate.read(boxes) { cyr, b ->
            if (cyr) { cyrillicBoxes += b.size; listOf(TextLine("ПЕРЕВОД z сzeskiego", quad, 0.971489f, frames(50, *IntArray(19) { 2 + it * 2 + it / 4 }))) }
            else listOf(perevod)
        }
        assertEquals(1, result.latinCalls)
        assertEquals(1, result.cyrillicCalls)
        assertEquals(1, cyrillicBoxes)
    }
}
