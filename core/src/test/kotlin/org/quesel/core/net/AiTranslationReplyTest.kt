package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiTranslationReplyTest {
    @Test
    fun plainJsonArrayIsTheTranslations() {
        assertEquals(listOf("Hallo", "Welt"), AiTranslationReply.parse("""["Hallo", "Welt"]""", 2))
    }

    @Test
    fun codeFenceAndProseAroundTheArrayAreIgnored() {
        val fenced = "```json\n[\"Hallo\", \"Welt\"]\n```"
        assertEquals(listOf("Hallo", "Welt"), AiTranslationReply.parse(fenced, 2))
        val prose = "Here are the translations:\n[\"Hallo\", \"Welt\"]\nDone."
        assertEquals(listOf("Hallo", "Welt"), AiTranslationReply.parse(prose, 2))
    }

    @Test
    fun segmentsObjectIsAccepted() {
        assertEquals(listOf("eins", "zwei"), AiTranslationReply.parse("""{"segments":["eins","zwei"]}""", 2))
        assertEquals(listOf("eins", "zwei"), AiTranslationReply.parse("""{"translations":["eins","zwei"]}""", 2))
    }

    @Test
    fun wrongLengthIsRejected() {
        assertNull(AiTranslationReply.parse("""["Hallo"]""", 2))
        assertNull(AiTranslationReply.parse("""["eins","zwei","drei"]""", 2))
    }

    @Test
    fun proseWithBracketsAroundTheArrayStillFindsIt() {
        assertEquals(listOf("Hallo", "Welt"), AiTranslationReply.parse("Here (see [1]):\n[\"Hallo\", \"Welt\"]", 2))
        assertEquals(listOf("Hallo", "Welt"), AiTranslationReply.parse("[\"Hallo\", \"Welt\"]\n(see [1])", 2))
        assertEquals(listOf("a", "b"), AiTranslationReply.parse("note {\"other\":[\"x\"]} [\"a\",\"b\"]", 2))
    }

    @Test
    fun wrongElementTypesAndGarbageAreRejected() {
        assertNull(AiTranslationReply.parse("""["Hallo", 2]""", 2))
        assertNull(AiTranslationReply.parse("""{"segments":["Hallo",null]}""", 2))
        assertNull(AiTranslationReply.parse("no json here", 1))
        assertNull(AiTranslationReply.parse("", 0))
    }

    @Test
    fun numberedLinesNeedEverySegmentExactlyOnce() {
        assertEquals(listOf("eins", "zwei"), AiTranslationReply.parseNumbered("[0] eins\n[1] zwei", 2))
        assertEquals(listOf("eins", "zwei"), AiTranslationReply.parseNumbered("[1] eins\n[2] zwei", 2))
        assertEquals(listOf("eins", "zwei"), AiTranslationReply.parseNumbered("[2] zwei\n[1] eins", 2))
    }

    @Test
    fun gapsDuplicatesAndHugeNumbersRejectTheNumberedForm() {
        assertNull(AiTranslationReply.parseNumbered("[0] eins\n[2] drei", 2))
        assertNull(AiTranslationReply.parseNumbered("[1] eins\n[1] zwei", 2))
        assertNull(AiTranslationReply.parseNumbered("[1] eins\n[999999999999] zwei", 2))
        assertNull(AiTranslationReply.parseNumbered("[3] drei\n[4] vier", 2))
        assertNull(AiTranslationReply.parseNumbered("[1] eins", 2))
        assertNull(AiTranslationReply.parseNumbered("[1] eins\n[2] zwei\n[3] drei", 2))
    }

    @Test
    fun theAcceptedReplyIsTheArrayOrTheNumberedForm() {
        assertEquals(listOf("Hallo", "Welt"), AiTranslationReply.parseEither("""["Hallo", "Welt"]""", 2))
        assertEquals(listOf("eins", "zwei"), AiTranslationReply.parseEither("[0] eins\n[1] zwei", 2))
        assertNull(AiTranslationReply.parseEither("no json here", 2))
    }

    @Test
    fun validJsonThatIsNoTranslationArrayIsRejected() {
        // The shape the AI translator must not cache: a well-formed answer that says something
        // other than "one translation per segment".
        assertNull(AiTranslationReply.parseEither("""{"message":"I cannot translate that"}""", 2))
        assertNull(AiTranslationReply.parseEither("""{"segments":"not an array"}""", 2))
        assertNull(AiTranslationReply.parseEither("""[1, 2]""", 2))
        assertNull(AiTranslationReply.parseEither("\"Hallo\"", 2))
        assertNull(AiTranslationReply.parseEither("""["nur eins"]""", 2))
    }
}
