package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

/** An exact screen-script vote tie must not depend on a hash map's iteration order. */
class ScriptMergeTieTest {
    private fun quad(top: Float) = Quad(
        floatArrayOf(0f, 10f, 10f, 0f),
        floatArrayOf(top, top, top + 5f, top + 5f),
    )

    private fun line(text: String, confidence: Float, q: Quad) = TextLine(text, q, confidence, FloatArray(text.length))

    @Test
    fun screenVoteTiesGoToTheFirstScriptInTheList() {
        val votes = HashMap<Script, Double>()
        votes[Script.CYRILLIC] = 1.0
        votes[Script.LATIN] = 1.0
        assertEquals(Script.LATIN, ScriptMerge.screenScript(votes))
        votes[Script.CJK] = 2.0
        votes[Script.LATIN] = 2.0
        assertEquals(Script.LATIN, ScriptMerge.screenScript(votes))
        assertEquals(null, ScriptMerge.screenScript(emptyMap()))
    }

    @Test
    fun mergeUsesTheScriptListTieBreakForTheScreenBonus() {
        val q1 = quad(0f); val q2 = quad(20f); val q3 = quad(40f)
        // Votes: Latin 3 + 1, Cyrillic 4: an exact tie. The tied q3 reading then gets the bonus.
        val latin = listOf(line("abc", 1.0f, q1), line("abc", 0.9f, q2), line("a", 1.0f, q3))
        val cyrillic = listOf(line("где", 0.9f, q1), line("абвг", 1.0f, q2), line("б", 1.0f, q3))
        val merged = ScriptMerge.merge(listOf(Script.LATIN to latin, Script.CYRILLIC to cyrillic))
        assertEquals(listOf("abc", "абвг", "a"), merged.map { it.text })
    }
}
