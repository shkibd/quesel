package org.quesel.core.net

import org.junit.Assert.assertArrayEquals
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

    /** The review's four-symbol word: one box 0..100 x 0..20 around "ABCD", break after B (or before C). */
    private fun fourSymbols(type: String, prefix: Boolean = false, symbolBoxes: Boolean = false): String {
        val symbols = "ABCD".mapIndexed { index, c ->
            val box = if (symbolBoxes) {
                val l = index * 25; val r = (index + 1) * 25
                ""","boundingBox":{"vertices":[{"x":$l,"y":0},{"x":$r,"y":0},{"x":$r,"y":20},{"x":$l,"y":20}]}"""
            } else ""
            val mark = if (index == (if (prefix) 2 else 1)) {
                ""","property":{"detectedBreak":{"type":"$type"${if (prefix) ",\"isPrefix\":true" else ""}}}"""
            } else ""
            """{"text":"$c"$mark$box}"""
        }.joinToString(",")
        return """{"symbols":[$symbols],"boundingBox":{"vertices":[{"x":0,"y":0},{"x":100,"y":0},{"x":100,"y":20},{"x":0,"y":20}]}}"""
    }

    /** The same four-symbol word turned 90 degrees clockwise: its reading direction is downward. */
    private fun rotatedFourSymbols(type: String): String {
        val symbols = "ABCD".mapIndexed { index, c ->
            val mark = if (index == 1) ""","property":{"detectedBreak":{"type":"$type"}}""" else ""
            """{"text":"$c"$mark}"""
        }.joinToString(",")
        return """{"symbols":[$symbols],"boundingBox":{"vertices":[{"x":0,"y":0},{"x":0,"y":100},{"x":-20,"y":100},{"x":-20,"y":0}]}}"""
    }

    @Test
    fun aSpaceBreakInsideAWordSplitsThePiecesAlongTheWord() {
        val line = parsed(fourSymbols("SPACE")).lines.single()
        assertEquals("AB CD", line.text)
        assertArrayEquals(floatArrayOf(0f, 0f, 100f, 20f), line.quad.bounds(), 0.01f)
        // A 12.5 %, B 37.5 %, the space, C 62.5 %, D 87.5 %: pieces share the box in reading order.
        assertArrayEquals(floatArrayOf(0.125f, 0.375f, 0.5f, 0.625f, 0.875f), line.charPos, 0.001f)
    }

    @Test
    fun aLineBreakInsideAWordSeparatesThePiecesAndMarksTheUnknownLine() {
        val lines = parsed(fourSymbols("LINE_BREAK")).lines
        assertEquals(listOf("AB", "CD"), lines.map { it.text })
        // AB is on the word's first line, so it gets its share. CD starts a line the answer does
        // not place: the whole word box stays, marked low precision instead of a false exact box.
        assertArrayEquals(floatArrayOf(0f, 0f, 50f, 20f), lines[0].quad.bounds(), 0.01f)
        assertEquals(1f, lines[0].confidence, 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 100f, 20f), lines[1].quad.bounds(), 0.01f)
        assertEquals(0.5f, lines[1].confidence, 0f)
    }

    @Test
    fun prefixAndSuffixBreaksInsideAWordSplitItTheSameWay() {
        for (prefix in listOf(false, true)) {
            val line = parsed(fourSymbols("SPACE", prefix = prefix)).lines.single()
            assertEquals("AB CD", line.text)
            assertArrayEquals(floatArrayOf(0.125f, 0.375f, 0.5f, 0.625f, 0.875f), line.charPos, 0.001f)
        }
    }

    @Test
    fun aRotatedWordSplitsAlongItsOwnDirection() {
        val line = parsed(rotatedFourSymbols("SPACE")).lines.single()
        assertEquals("AB CD", line.text)
        // Turned 90 degrees, the pieces are above and below each other; the positions run
        // downward in reading order instead of collapsing onto the x axis.
        assertArrayEquals(floatArrayOf(-20f, 0f, 0f, 100f), line.quad.bounds(), 0.01f)
        assertArrayEquals(floatArrayOf(0.125f, 0.375f, 0.5f, 0.625f, 0.875f), line.charPos, 0.001f)
    }

    @Test
    fun symbolBoxesPlaceBothPiecesOfASplitWord() {
        val lines = parsed(fourSymbols("LINE_BREAK", symbolBoxes = true)).lines
        assertEquals(listOf("AB", "CD"), lines.map { it.text })
        assertArrayEquals(floatArrayOf(0f, 0f, 50f, 20f), lines[0].quad.bounds(), 0.01f)
        assertArrayEquals(floatArrayOf(50f, 0f, 100f, 20f), lines[1].quad.bounds(), 0.01f)
        // The symbols' own boxes place the second line exactly: no low-precision mark.
        assertEquals(1f, lines[1].confidence, 0f)
    }
}
