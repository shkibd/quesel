package org.quesel.core.verify.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.net.AiTranslationReply

/**
 * Independent verification of the AI translator's reply parser (review finding 1.11). The parser
 * is the guard that keeps a line break or a faked "[n]" marker inside one segment from shifting
 * the translations onto the wrong segment, so the shapes a model really answers are checked here.
 */
class AiTranslationReplyVerifyTest {
    private fun parse(reply: String, count: Int) = AiTranslationReply.parse(reply, count)

    @Test
    fun plainJsonArrayKeepsOrder() {
        assertEquals(listOf("eins", "zwei", "drei"), parse("""["eins", "zwei", "drei"]""", 3))
    }

    @Test
    fun codeFencesWithAndWithoutLanguageTag() {
        assertEquals(listOf("Hallo", "Welt"), parse("```json\n[\"Hallo\", \"Welt\"]\n```", 2))
        assertEquals(listOf("Hallo", "Welt"), parse("```\n[\"Hallo\", \"Welt\"]\n```", 2))
    }

    @Test
    fun proseBeforeAndAfterTheArray() {
        assertEquals(listOf("Hallo", "Welt"), parse("Here are the translations:\n[\"Hallo\", \"Welt\"]\nDone.", 2))
        assertEquals(listOf("Hallo", "Welt"), parse("Sure.\n```json\n[\"Hallo\", \"Welt\"]\n```\nAnything else?", 2))
    }

    @Test
    fun objectWrappingTheArray() {
        assertEquals(listOf("eins", "zwei"), parse("""{"segments":["eins","zwei"]}""", 2))
        assertEquals(listOf("eins", "zwei"), parse("""{"translations":["eins","zwei"]}""", 2))
        assertEquals(listOf("eins", "zwei"), parse("Here: {\"segments\":[\"eins\",\"zwei\"]} ok", 2))
    }

    @Test
    fun escapedQuotesAndNewlinesInsideStringsSurvive() {
        // The reply carries JSON escapes; the translations must come back decoded, one per input.
        val reply = """["Er sagte \"Hallo\"", "Zeile 1\nZeile 2"]"""
        assertEquals(listOf("Er sagte \"Hallo\"", "Zeile 1\nZeile 2"), parse(reply, 2))
    }

    @Test
    fun unicodeEscapesAndNonLatinTextSurvive() {
        assertEquals(listOf("café", "日本語"), parse("""["caf\u00e9", "\u65e5\u672c\u8a9e"]""", 2))
        assertEquals(listOf("Привет", "مرحبا"), parse("""["Привет", "مرحبا"]""", 2))
    }

    @Test
    fun aWrongCountIsRejectedInsteadOfShifted() {
        assertNull("fewer answers than inputs", parse("""["Hallo"]""", 2))
        assertNull("more answers than inputs", parse("""["eins","zwei","drei"]""", 2))
        assertNull("fewer in the object shape", parse("""{"segments":["Hallo"]}""", 2))
    }

    @Test
    fun wrongElementTypesAndGarbageAreRejected() {
        assertNull(parse("""["Hallo", 2]""", 2))
        assertNull(parse("""{"segments":["Hallo",null]}""", 2))
        assertNull(parse("no json here", 1))
        assertNull(parse("", 0))
    }

    @Test
    fun aMalformedObjectCanStillGiveUpItsArray() {
        // A truncated object wrapper is not a reason to drop correct translations: the array
        // fallback finds the requested strings and the count check still guards the length.
        assertEquals(listOf("a"), parse("```json\n{\"segments\":[\"a\"]\n```", 1))
    }

    @Test
    fun bracketsInTheProseDoNotProduceAWrongHedge() {
        // Safety property: whatever the parser accepts has exactly one string per input, so a
        // half-parsed or reordered answer can never be shown against the wrong segment.
        val replies = listOf(
            "Here [sic] are the translations: [\"a\",\"b\"]",
            "[\"a\",\"b\"] (see [1])",
            "note {\"other\":[\"x\"]} [\"a\",\"b\"]",
            "[\"a\",\"b\"] and [\"c\"]",
        )
        for (reply in replies) {
            val out = parse(reply, 2)
            assertTrue("accepted a wrong shape: $reply -> $out", out == null || out.size == 2)
        }
    }

    /**
     * A parenthetical or a citation in the prose around a perfectly valid array must not hide
     * the array: the parser scans every candidate bracket pair, not only the outermost span.
     */
    @Test
    fun proseBracketsBeforeTheArrayStillFindTheArray() {
        assertEquals(listOf("Hallo", "Welt"), parse("Here (see [1]):\n[\"Hallo\", \"Welt\"]", 2))
        assertEquals(listOf("Hallo", "Welt"), parse("[\"Hallo\", \"Welt\"]\n(see [1])", 2))
    }
}
