package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent checks of the batching specification from the verification brief. Nothing here
 * looks at the implementation; every case is derived from the documented limits and the greedy
 * rule of [TranslateBatches.split].
 */
class VerifyTranslateBatchesTest {

    private fun utf8Bytes(texts: List<String>): Long =
        texts.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() }

    private fun assertChunksReconstruct(input: List<String>, chunks: List<List<String>>) {
        assertEquals("chunks must flatten back to the input", input, chunks.flatten())
        assertTrue("a chunk must never be empty", chunks.none { it.isEmpty() })
    }

    // ---- split: the general greedy rule ----

    @Test
    fun splitEmptyInputGivesNoChunks() {
        val chunks = TranslateBatches.split(emptyList(), 10, 100) { it.length.toLong() }
        assertEquals(emptyList<List<String>>(), chunks)
    }

    @Test
    fun splitPreservesOrderDuplicatesAndEmptyStrings() {
        val texts = listOf("b", "", "a", "b", "")
        val chunks = TranslateBatches.split(texts, 10, 100) { it.length.toLong() }
        assertChunksReconstruct(texts, chunks)
        assertEquals(listOf(texts), chunks)
    }

    @Test
    fun splitClosesAChunkOnlyWhenTheNextTextWouldBreakTheCountLimit() {
        val texts = List(7) { "t$it" }
        val chunks = TranslateBatches.split(texts, 3, 1000) { 1L }
        assertEquals(listOf(3, 3, 1), chunks.map { it.size })
        assertChunksReconstruct(texts, chunks)
    }

    @Test
    fun splitAcceptsExactlyMaxCount() {
        val texts = List(3) { "t$it" }
        val chunks = TranslateBatches.split(texts, 3, 1000) { 1L }
        assertEquals(listOf(texts), chunks)
    }

    @Test
    fun splitAcceptsExactlyTheSizeBudget() {
        // 4 + 4 == budget, so the first two share a chunk; the third would exceed it.
        val texts = listOf("aaaa", "aaaa", "aaaa")
        val chunks = TranslateBatches.split(texts, 10, 8) { it.length.toLong() }
        assertEquals(listOf(listOf("aaaa", "aaaa"), listOf("aaaa")), chunks)
    }

    @Test
    fun splitAcceptsAZeroSizedTextAtExactlyTheBudget() {
        val texts = listOf("abcd", "")
        val chunks = TranslateBatches.split(texts, 10, 4) { it.length.toLong() }
        assertEquals(listOf(texts), chunks)
    }

    @Test
    fun splitGreedyPackingDoesNotSkipASmallTextThatFits() {
        // sizes 2, 5, 1 with budget 6: [2] cannot take 5, then [5, 1] fills the budget.
        val texts = listOf("ab", "abcde", "a")
        val chunks = TranslateBatches.split(texts, 10, 6) { it.length.toLong() }
        assertEquals(listOf(listOf("ab"), listOf("abcde", "a")), chunks)
    }

    @Test
    fun splitDoesNotReorderToFillEarlierSpace() {
        // sizes 5, 1, 3 with budget 6: [5, 1] then [3]; the 3 is never moved earlier.
        val texts = listOf("abcde", "a", "abc")
        val chunks = TranslateBatches.split(texts, 10, 6) { it.length.toLong() }
        assertEquals(listOf(listOf("abcde", "a"), listOf("abc")), chunks)
    }

    @Test
    fun splitKeepsASingleTextThatExceedsTheBudgetAlone() {
        val chunks = TranslateBatches.split(listOf("abcdefghij"), 10, 4) { it.length.toLong() }
        assertEquals(listOf(listOf("abcdefghij")), chunks)
    }

    @Test
    fun splitDoesNotMergeAnOversizedTextWithItsNeighbours() {
        val texts = listOf("a", "abcdefghij", "b")
        val chunks = TranslateBatches.split(texts, 10, 4) { it.length.toLong() }
        assertEquals(listOf(listOf("a"), listOf("abcdefghij"), listOf("b")), chunks)
    }

    @Test
    fun splitSeparatesConsecutiveOversizedTexts() {
        val texts = listOf("abcdefghij", "klmnopqrst")
        val chunks = TranslateBatches.split(texts, 10, 4) { it.length.toLong() }
        assertEquals(listOf(listOf("abcdefghij"), listOf("klmnopqrst")), chunks)
    }

    @Test
    fun splitSumsSizesInLongArithmetic() {
        // size returns Long: 2e9 fits an Int, but two of them (4e9) exceed Int.MAX_VALUE while
        // each is still within the Int budget, so they must be separate chunks.
        val texts = listOf("a", "b")
        val chunks = TranslateBatches.split(texts, 10, Int.MAX_VALUE) { 2_000_000_000L }
        assertEquals(listOf(listOf("a"), listOf("b")), chunks)
    }

    @Test
    fun splitTreatsASizeAboveTheBudgetAsOversized() {
        val texts = listOf("x", "y")
        val chunks = TranslateBatches.split(texts, 10, 1) { 3_000_000_000L }
        assertEquals(listOf(listOf("x"), listOf("y")), chunks)
    }

    @Test
    fun splitWithMaxCountOneMakesOneChunkPerText() {
        val texts = listOf("a", "", "b")
        val chunks = TranslateBatches.split(texts, 1, 100) { it.length.toLong() }
        assertEquals(listOf(listOf("a"), listOf(""), listOf("b")), chunks)
    }

    @Test
    fun splitRejectsAZeroBudgetAsACallerError() {
        // A zero budget is a caller error: the provider functions never pass one, so fail loudly
        // instead of silently accepting a request with no room for any text.
        assertThrows(IllegalArgumentException::class.java) {
            TranslateBatches.split(listOf("", ""), 10, 0) { 0L }
        }
    }

    @Test
    fun splitRejectsAZeroBudgetEvenWhenATextWouldGoAlone() {
        assertThrows(IllegalArgumentException::class.java) {
            TranslateBatches.split(listOf("", "a", ""), 10, 0) { it.length.toLong() }
        }
    }

    // ---- deepl: at most 50 texts and 131072 UTF-8 bytes of text per chunk ----

    @Test
    fun deeplEmptyInputGivesNoChunks() {
        assertEquals(emptyList<List<String>>(), TranslateBatches.deepl(emptyList()))
    }

    @Test
    fun deeplSplitsMoreThanFiftyTextsWithinTheCountLimit() {
        val texts = List(51) { "t$it" }
        val chunks = TranslateBatches.deepl(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue("deepl allows at most 50 texts per chunk", chunks.all { it.size <= 50 })
        assertTrue(chunks.size >= 2)
    }

    @Test
    fun deeplKeepsEveryChunkWithinTheUtf8ByteBudget() {
        val texts = List(20) { "a".repeat(10000) }
        val chunks = TranslateBatches.deepl(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { it.size <= 50 })
        assertTrue("each chunk must stay within 131072 UTF-8 bytes", chunks.all { utf8Bytes(it) <= 131072 })
        assertTrue(chunks.size >= 2)
    }

    @Test
    fun deeplMeasuresTheBudgetInUtf8BytesNotCharacters() {
        // 30000 euro signs are 90000 UTF-8 bytes but only 30000 characters each; together they
        // are 180000 bytes, so they cannot share a chunk even though their lengths sum to 60000.
        val texts = listOf("\u20ac".repeat(30000), "\u20ac".repeat(30000))
        val chunks = TranslateBatches.deepl(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { utf8Bytes(it) <= 131072 })
        assertEquals(2, chunks.size)
    }

    @Test
    fun deeplSendsAnOversizedTextAlone() {
        val oversized = "a".repeat(140000)
        val texts = listOf("before", oversized, "after")
        val chunks = TranslateBatches.deepl(texts)
        assertChunksReconstruct(texts, chunks)
        assertEquals(listOf(oversized), chunks.single { oversized in it })
    }

    @Test
    fun deeplPreservesDuplicatesAndEmptyStrings() {
        val texts = listOf("", "same", "", "same", "")
        val chunks = TranslateBatches.deepl(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { it.size <= 50 })
    }

    // ---- microsoft: at most 100 texts and 50000 String.length characters per chunk ----

    @Test
    fun microsoftEmptyInputGivesNoChunks() {
        assertEquals(emptyList<List<String>>(), TranslateBatches.microsoft(emptyList()))
    }

    @Test
    fun microsoftSplitsMoreThanAHundredTextsWithinTheCountLimit() {
        val texts = List(101) { "t$it" }
        val chunks = TranslateBatches.microsoft(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue("microsoft allows at most 100 texts per chunk", chunks.all { it.size <= 100 })
        assertTrue(chunks.size >= 2)
    }

    @Test
    fun microsoftKeepsEveryChunkWithinTheCharacterBudget() {
        val texts = listOf("a".repeat(30000), "b".repeat(30000), "c".repeat(30000))
        val chunks = TranslateBatches.microsoft(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { it.size <= 100 })
        assertTrue("each chunk must stay within 50000 characters", chunks.all { chunk ->
            chunk.sumOf { it.length } <= 50000
        })
        assertTrue(chunks.size >= 2)
    }

    @Test
    fun microsoftMeasuresTheBudgetInStringLengthNotCodePoints() {
        // Each emoji is one code point but String.length 2: 15000 of them are length 30000, so
        // two such texts (length 60000) cannot share the 50000 character budget.
        val texts = listOf("\uD83D\uDE00".repeat(15000), "\uD83D\uDE00".repeat(15000))
        val chunks = TranslateBatches.microsoft(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { chunk -> chunk.sumOf { it.length } <= 50000 })
        assertEquals(2, chunks.size)
    }

    @Test
    fun microsoftSendsAnOversizedTextAlone() {
        val oversized = "a".repeat(60000)
        val texts = listOf("before", oversized, "after")
        val chunks = TranslateBatches.microsoft(texts)
        assertChunksReconstruct(texts, chunks)
        assertEquals(listOf(oversized), chunks.single { oversized in it })
    }

    @Test
    fun microsoftPreservesDuplicatesAndEmptyStrings() {
        val texts = listOf("", "same", "", "same", "")
        val chunks = TranslateBatches.microsoft(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { it.size <= 100 })
    }

    // ---- google: at most 128 texts and 100000 UTF-8 bytes of text per chunk ----

    @Test
    fun googleEmptyInputGivesNoChunks() {
        assertEquals(emptyList<List<String>>(), TranslateBatches.google(emptyList()))
    }

    @Test
    fun googleSplitsMoreThanOneHundredAndTwentyEightTextsWithinTheCountLimit() {
        val texts = List(129) { "t$it" }
        val chunks = TranslateBatches.google(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue("google allows at most 128 texts per chunk", chunks.all { it.size <= 128 })
        assertTrue(chunks.size >= 2)
    }

    @Test
    fun googleKeepsEveryChunkWithinTheUtf8ByteBudget() {
        val texts = List(20) { "a".repeat(9000) }
        val chunks = TranslateBatches.google(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { it.size <= 128 })
        assertTrue("each chunk must stay within 100000 UTF-8 bytes", chunks.all { utf8Bytes(it) <= 100000 })
        assertTrue(chunks.size >= 2)
    }

    @Test
    fun googleMeasuresTheBudgetInUtf8BytesNotCharacters() {
        // 20000 euro signs are 60000 UTF-8 bytes but only 20000 characters each; together they
        // are 120000 bytes and cannot share a chunk.
        val texts = listOf("\u20ac".repeat(20000), "\u20ac".repeat(20000))
        val chunks = TranslateBatches.google(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { utf8Bytes(it) <= 100000 })
        assertEquals(2, chunks.size)
    }

    @Test
    fun googleSendsAnOversizedTextAlone() {
        val oversized = "a".repeat(120000)
        val texts = listOf("before", oversized, "after")
        val chunks = TranslateBatches.google(texts)
        assertChunksReconstruct(texts, chunks)
        assertEquals(listOf(oversized), chunks.single { oversized in it })
    }

    @Test
    fun googlePreservesDuplicatesAndEmptyStrings() {
        val texts = listOf("", "same", "", "same", "")
        val chunks = TranslateBatches.google(texts)
        assertChunksReconstruct(texts, chunks)
        assertTrue(chunks.all { it.size <= 128 })
    }
}
