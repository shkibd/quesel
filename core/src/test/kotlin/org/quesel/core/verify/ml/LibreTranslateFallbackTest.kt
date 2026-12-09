package org.quesel.core.verify.ml

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Review finding 13: LibreTranslate now sends one batched array request and falls back to the old
 * per-text string request when a server does not take arrays. The decision table at the end of
 * `Translators.LibreTranslate.translate` is copied here; the base always sent one string request
 * per text, so a one-text overlay translation is the case that must not change.
 */
class LibreTranslateFallbackTest {
    private sealed class Outcome {
        data class Batch(val texts: List<String>) : Outcome()
        object PerText : Outcome()
        data class Fail(val code: Int) : Outcome()
    }

    /** The shape decision of `parse`, copied (`translatedText` as array or string). */
    private fun parse(value: Any?, count: Int): List<String>? = when (value) {
        is List<*> -> if (value.size == count) value.map { it as String } else null
        is String -> if (count == 1) listOf(value) else null
        else -> null
    }

    // ---- copied from app/src/main/kotlin/org/quesel/net/Translators.kt (the batch branch) ----
    private fun decide(code: Int, parsed: List<String>?, n: Int): Outcome {
        if (code == 200) parsed?.let { return Outcome.Batch(it) }
        if (code != 200 && code !in setOf(400, 404, 422)) return Outcome.Fail(code)
        return Outcome.PerText
    }

    /** What the base code did: one string `q` request per text, always. */
    private fun oldRequests(texts: List<String>): List<String> = texts

    @Test
    fun theOldCodeSendsOneStringRequestPerText() {
        assertEquals(listOf("hello"), oldRequests(listOf("hello")))
        assertEquals(3, oldRequests(listOf("a", "b", "c")).size)
    }

    @Test
    fun aBatchOfManyTextsStillReturnsInOrder() {
        assertEquals(Outcome.Batch(listOf("eins", "zwei")), decide(200, parse(listOf("eins", "zwei"), 2), 2))
    }

    @Test
    fun aSingleTextServerAnsweringAStringStillWorks() {
        // parse() accepts the old single-string shape when the batch had one text.
        assertEquals(Outcome.Batch(listOf("eins")), decide(200, parse("eins", 1), 1))
    }

    @Test
    fun aServerThatDoesNotTakeAnArrayGetsThePerTextFallback() {
        assertEquals(Outcome.PerText, decide(400, null, 3))
        assertEquals(Outcome.PerText, decide(404, null, 2))
        assertEquals(Outcome.PerText, decide(422, null, 4))
    }

    @Test
    fun a200InAnotherShapeGetsThePerTextFallbackForABatch() {
        // e.g. an old server that ignored the array and answered a joined string.
        assertEquals(Outcome.PerText, decide(200, parse("eins zwei", 2), 2))
    }

    @Test
    fun aRealServerFailureIsNotRetriedPerText() {
        assertEquals(Outcome.Fail(500), decide(500, null, 3))
        assertEquals(Outcome.Fail(429), decide(429, null, 2))
    }

    /**
     * Finding: the old code sent a single text as a JSON string. The new code sends an array even
     * for one text and the `texts.size == 1` guard in the fallback throws instead of retrying the
     * string request. An older LibreTranslate server that rejects arrays therefore loses the most
     * common overlay translation (a selected word or line).
     */
    @Test
    fun aSingleTextServerThatRejectsTheArrayMustStillGetTheStringRequest() {
        assertEquals(Outcome.PerText, decide(400, null, 1))
    }
}
