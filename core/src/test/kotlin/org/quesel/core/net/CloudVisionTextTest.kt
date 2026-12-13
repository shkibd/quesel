package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudVisionTextTest {
    private fun word(text: String, next: CloudVisionBreak, left: Float, right: Float) =
        CloudVisionWord(
            text, next,
            floatArrayOf(left, right, right, left),
            floatArrayOf(0f, 0f, 10f, 10f),
        )

    @Test
    fun cjkWithoutBreaksJoinsWithoutSpaces() {
        val lines = CloudVisionLines.join(
            listOf(
                word("你", CloudVisionBreak.NONE, 0f, 0.3f),
                word("好", CloudVisionBreak.NONE, 0.3f, 0.6f),
                word("！", CloudVisionBreak.NONE, 0.6f, 1f),
            ),
        )
        assertEquals(listOf("你好！"), lines.map { it.text })
    }

    @Test
    fun spacingBreaksJoinWordsWithOneSpace() {
        val lines = CloudVisionLines.join(
            listOf(
                word("Hello", CloudVisionBreak.SPACE, 0f, 0.4f),
                word("world", CloudVisionBreak.NONE, 0.5f, 1f),
            ),
        )
        assertEquals(listOf("Hello world"), lines.map { it.text })
    }

    @Test
    fun punctuationWithoutABreakStaysAttached() {
        val lines = CloudVisionLines.join(
            listOf(
                word("Hello", CloudVisionBreak.SPACE, 0f, 0.4f),
                word("world", CloudVisionBreak.NONE, 0.5f, 0.9f),
                word("！", CloudVisionBreak.NONE, 0.9f, 1f),
            ),
        )
        assertEquals(listOf("Hello world！"), lines.map { it.text })
    }

    @Test
    fun aLineBreakStartsANewLine() {
        val lines = CloudVisionLines.join(
            listOf(
                word("first", CloudVisionBreak.LINE, 0f, 0.4f),
                word("second", CloudVisionBreak.NONE, 0f, 0.5f),
            ),
        )
        assertEquals(listOf("first", "second"), lines.map { it.text })
    }

    @Test
    fun aHyphenEndsTheLineWithADash() {
        val lines = CloudVisionLines.join(
            listOf(
                word("co", CloudVisionBreak.HYPHEN, 0f, 0.4f),
                word("operate", CloudVisionBreak.NONE, 0f, 0.6f),
            ),
        )
        assertEquals(listOf("co-", "operate"), lines.map { it.text })
    }

    @Test
    fun characterPositionsMatchTheJoinedText() {
        val lines = CloudVisionLines.join(
            listOf(
                word("你", CloudVisionBreak.SPACE, 0f, 0.2f),
                word("好", CloudVisionBreak.NONE, 0.2f, 0.4f),
                word("！", CloudVisionBreak.LINE, 0.4f, 0.6f),
                word("next", CloudVisionBreak.NONE, 0f, 0.4f),
            ),
        )
        assertEquals(listOf("你 好！", "next"), lines.map { it.text })
        for (line in lines) assertEquals(line.text.length, line.charPos.size)
        assertTrue(lines[0].charPos.all { it in 0f..1f })
    }
}
