package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudVisionReadTest {
    /** A word with [detectedBreak] on its last symbol, or on its first when [prefix]. */
    private fun word(text: String, left: Int, right: Int, detectedBreak: String? = null, prefix: Boolean = false): String {
        val breakAt = if (prefix) 0 else text.lastIndex
        val symbols = text.mapIndexed { index, c ->
            val isPrefix = if (prefix) ""","isPrefix":true""" else ""
            val property = if (index == breakAt && detectedBreak != null)
                ""","property":{"detectedBreak":{"type":"$detectedBreak"$isPrefix}}""" else ""
            """{"text":"$c"$property}"""
        }.joinToString(",")
        return """{"symbols":[$symbols],"boundingBox":{"vertices":[
            {"x":$left,"y":0},{"x":$right,"y":0},{"x":$right,"y":10},{"x":$left,"y":10}]}}"""
    }

    private fun answer(vararg words: String): String =
        """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[{"paragraphs":[{"words":[${words.joinToString(",")}]}]}]}]}}]}"""

    private fun parsed(vararg words: String): CloudVisionRead.Text {
        val read = CloudVisionRead.parse(answer(*words))
        assertTrue("expected text, got $read", read is CloudVisionRead.Text)
        return read as CloudVisionRead.Text
    }

    private fun lines(vararg words: String): List<String> = parsed(*words).lines.map { it.text }

    @Test
    fun eachParagraphOfTheAnswerKeepsItsOwnId() {
        val heading = word("Wetter", 0, 60, "LINE_BREAK")
        val first = word("Am", 0, 20, "SPACE") + "," + word("Samstag", 25, 90, "LINE_BREAK")
        val second = word("regnet", 0, 60, "SPACE") + "," + word("es.", 65, 90)
        val json = """{"responses":[{"fullTextAnnotation":{"pages":[{"blocks":[
            {"paragraphs":[{"words":[$heading]}]},
            {"paragraphs":[{"words":[$first,$second]},{"words":[$heading]}]}]}]}}]}"""
        val read = CloudVisionRead.parse(json) as CloudVisionRead.Text
        assertEquals(listOf("Wetter", "Am Samstag", "regnet es.", "Wetter"), read.lines.map { it.text })
        // Lines of one paragraph share its id; another paragraph, in the same block or not, has its own.
        assertEquals(listOf(0, 1, 1, 2), read.lines.map { it.paragraph })
    }

    @Test
    fun cjkWithoutBreaksStaysTogether() {
        assertEquals(listOf("你好！"), lines(word("你", 0, 30), word("好", 30, 60), word("！", 60, 100)))
    }

    @Test
    fun latinSpacesComeFromTheDetectedBreak() {
        assertEquals(listOf("Hello world"), lines(word("Hello", 0, 40, "SPACE"), word("world", 50, 100)))
    }

    @Test
    fun sureSpaceAlsoSeparates() {
        assertEquals(listOf("one two"), lines(word("one", 0, 40, "SURE_SPACE"), word("two", 50, 100)))
    }

    @Test
    fun prefixSpaceBeforeTheSecondWordJoinsWithOneSpace() {
        assertEquals(
            listOf("Hello world"),
            lines(word("Hello", 0, 40), word("world", 50, 100, "SPACE", prefix = true)),
        )
    }

    @Test
    fun prefixSpaceOnTheFirstSymbolOfAMultiSymbolWord() {
        assertEquals(
            listOf("to do list"),
            lines(
                word("to", 0, 20),
                word("do", 25, 45, "SPACE", prefix = true),
                word("list", 50, 80, "SPACE", prefix = true),
            ),
        )
    }

    @Test
    fun prefixLineBreakStartsANewLine() {
        assertEquals(
            listOf("one", "two"),
            lines(word("one", 0, 40), word("two", 0, 50, "LINE_BREAK", prefix = true)),
        )
    }

    @Test
    fun aBoundaryReportedBothAsSuffixAndPrefixGivesOneSpace() {
        assertEquals(
            listOf("Hello world"),
            lines(
                word("Hello", 0, 40, "SPACE"),
                word("world", 50, 100, "SPACE", prefix = true),
            ),
        )
    }

    @Test
    fun unknownBreakJoinsWithoutASpace() {
        assertEquals(listOf("你好"), lines(word("你", 0, 30, "UNKNOWN"), word("好", 30, 60)))
    }

    @Test
    fun punctuationWithoutABreakStaysAttached() {
        assertEquals(
            listOf("Hello world!"),
            lines(word("Hello", 0, 40, "SPACE"), word("world", 50, 90), word("!", 90, 100)),
        )
    }

    @Test
    fun lineBreakStartsANewLine() {
        assertEquals(listOf("one", "two"), lines(word("one", 0, 40, "LINE_BREAK"), word("two", 0, 50)))
    }

    @Test
    fun eolSureSpaceStartsANewLine() {
        assertEquals(listOf("one", "two"), lines(word("one", 0, 40, "EOL_SURE_SPACE"), word("two", 0, 50)))
    }

    @Test
    fun hyphenEndsTheLine() {
        assertEquals(listOf("co-", "operate"), lines(word("co", 0, 40, "HYPHEN"), word("operate", 0, 60)))
    }

    @Test
    fun characterPositionsMatchTheJoinedText() {
        val lines = parsed(
            word("你", 0, 20),
            word("好", 20, 40, "SPACE"),
            word("Hello", 50, 100, "SPACE"),
            word("world", 100, 150, "LINE_BREAK"),
            word("next", 0, 40),
        ).lines
        assertEquals(listOf("你好 Hello world", "next"), lines.map { it.text })
        for (line in lines) assertEquals(line.text.length, line.charPos.size)
    }

    @Test
    fun characterPositionsMatchTheJoinedTextWithPrefixBreaks() {
        val lines = parsed(
            word("Hello", 0, 40),
            word("world", 50, 100, "SPACE", prefix = true),
            word("next", 0, 40, "LINE_BREAK", prefix = true),
            word("line", 0, 40),
        ).lines
        assertEquals(listOf("Hello world", "nextline"), lines.map { it.text })
        for (line in lines) assertEquals(line.text.length, line.charPos.size)
        assertTrue(lines.flatMap { it.charPos.toList() }.all { it in 0f..1f })
    }
}
