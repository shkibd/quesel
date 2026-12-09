package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A non-Latin reader's all-Latin guess must not beat the Latin specialist on a Latin screen, and
 * must not be emitted at all when the Latin reader found nothing; a genuine Cyrillic word still
 * survives on a mostly Latin screen.
 */
class ScriptMergeAuthorityTest {
    private fun quad(y: Float) = Quad(
        floatArrayOf(0f, 10f, 10f, 0f),
        floatArrayOf(y, y, y + 5f, y + 5f),
    )

    @Test
    fun aCyrillicModelsAllLatinGuessDoesNotBeatTheLatinReader() {
        val q1 = quad(0f)
        val q2 = quad(9f)
        val merged = ScriptMerge.merge(
            listOf(
                Script.LATIN to listOf(
                    TextLine("Gdańsk", q1, 0.60f, FloatArray(6)),
                    TextLine("Reszta tekstu", q2, 0.90f, FloatArray(13)),
                ),
                Script.CYRILLIC to listOf(
                    TextLine("clwb", q1, 1.0f, FloatArray(4)),
                    TextLine("Reszta tekstu", q2, 0.90f, FloatArray(13)),
                ),
            ),
        )
        assertTrue("the Latin specialist must keep 'Gdańsk', got ${merged.map { it.text }}", merged.any { it.text == "Gdańsk" })
        assertTrue("the junk 'clwb' must not win", merged.none { it.text == "clwb" })
    }

    @Test
    fun anAllLatinGuessWithNoLatinReadingIsDropped() {
        val q1 = quad(0f)
        val q2 = quad(9f)
        val merged = ScriptMerge.merge(
            listOf(
                Script.LATIN to listOf(TextLine("Reszta tekstu", q1, 0.90f, FloatArray(13))),
                Script.CYRILLIC to listOf(TextLine("cYanmaGelowb", q2, 1.0f, FloatArray(12))),
            ),
        )
        assertEquals(listOf("Reszta tekstu"), merged.map { it.text })
    }

    @Test
    fun aGenuineCyrillicWordSurvivesOnALatinScreen() {
        val q1 = quad(0f)
        val q2 = quad(9f)
        val merged = ScriptMerge.merge(
            listOf(
                Script.LATIN to listOf(
                    TextLine("Hello world", q1, 0.99f, FloatArray(11)),
                    TextLine("  ", q2, 0.99f, FloatArray(2)),
                ),
                Script.CYRILLIC to listOf(
                    TextLine("Hello world", q1, 0.80f, FloatArray(11)),
                    TextLine("Привет", q2, 0.90f, FloatArray(6)),
                ),
            ),
        )
        assertTrue("a real Cyrillic word must survive, got ${merged.map { it.text }}", merged.any { it.text == "Привет" })
    }

    @Test
    fun digitsOnlyTheCyrillicReaderReadAreKept() {
        val q1 = quad(0f)
        val q2 = quad(9f)
        val merged = ScriptMerge.merge(
            listOf(
                Script.LATIN to listOf(TextLine("Reszta tekstu", q1, 0.90f, FloatArray(13))),
                Script.CYRILLIC to listOf(TextLine("12:30", q2, 0.95f, FloatArray(5))),
            ),
        )
        assertTrue("a time is not a Latin guess, got ${merged.map { it.text }}", merged.any { it.text == "12:30" })
    }
}
