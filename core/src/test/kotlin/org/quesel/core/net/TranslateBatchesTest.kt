package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateBatchesTest {
    @Test
    fun emptyInputNeedsNoRequest() {
        assertEquals(emptyList<List<String>>(), TranslateBatches.split(emptyList(), 10, 100) { it.length.toLong() })
        assertEquals(emptyList<List<String>>(), TranslateBatches.deepl(emptyList()))
    }

    @Test
    fun orderIsKeptWhenTheBatchesAreJoinedBack() {
        val texts = (0 until 237).map { "text $it" }
        val joined = TranslateBatches.google(texts).flatten()
        assertEquals(texts, joined)
    }

    @Test
    fun countLimitSplitsEvenWhenEveryTextIsTiny() {
        val texts = List(101) { "x" }
        val batches = TranslateBatches.deepl(texts)
        assertEquals(listOf(50, 50, 1), batches.map { it.size })
    }

    @Test
    fun exactCountAndBudgetAreNotSplit() {
        val texts = List(50) { "ab" }
        assertEquals(1, TranslateBatches.split(texts, 50, 100) { it.length.toLong() }.size)
    }

    @Test
    fun byteBudgetSplitsAndKeepsTheOrder() {
        val texts = listOf("aaaa", "bb", "c", "dddd")
        // 4 + 2 = 6 fits exactly; "c" would make 7.
        val batches = TranslateBatches.split(texts, 50, 6) { it.length.toLong() }
        assertEquals(listOf(listOf("aaaa", "bb"), listOf("c", "dddd")), batches)
    }

    @Test
    fun aSingleTextOverBudgetIsSentAlone() {
        val texts = listOf("1234567", "x", "y")
        val batches = TranslateBatches.split(texts, 50, 6) { it.length.toLong() }
        assertEquals(listOf(listOf("1234567"), listOf("x", "y")), batches)
    }

    @Test
    fun anOverBudgetTextDoesNotJoinTheNextBatch() {
        val texts = listOf("ok", "this one is too long", "ok")
        val batches = TranslateBatches.split(texts, 50, 5) { it.length.toLong() }
        assertEquals(listOf(listOf("ok"), listOf("this one is too long"), listOf("ok")), batches)
    }

    @Test
    fun deeLBatchesStayUnderTheBodyAndTextLimits() {
        // 50 texts of 3000 bytes: over both the text count and the 128 KiB body on their own.
        val texts = List(50) { i -> (i % 10).toString().repeat(3000) }
        val batches = TranslateBatches.deepl(texts)
        assertEquals(texts, batches.flatten())
        assertTrue(batches.size > 1)
        for (batch in batches) {
            assertTrue("batch of ${batch.size} texts", batch.size <= TranslateBatches.DEEPL_MAX_TEXTS)
            val body = batch.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() + 3 }
            assertTrue("body estimate $body", body <= TranslateBatches.DEEPL_MAX_BODY_BYTES - 256)
        }
    }

    @Test
    fun googleSplitsAt128Segments() {
        val texts = List(257) { "s$it" }
        val batches = TranslateBatches.google(texts)
        assertEquals(listOf(128, 128, 1), batches.map { it.size })
        assertEquals(texts, batches.flatten())
    }

    @Test
    fun microsoftSplitsAtItsCharacterBudgetAndElementCount() {
        val texts = List(6) { "x".repeat(10_000) }
        val batches = TranslateBatches.microsoft(texts)
        assertEquals(texts, batches.flatten())
        assertEquals(listOf(4, 2), batches.map { it.size })
        for (batch in batches) assertTrue(batch.size <= TranslateBatches.MICROSOFT_MAX_ELEMENTS)
        assertEquals(listOf(73), TranslateBatches.microsoft(List(73) { "x" }).map { it.size })
        assertEquals(listOf(100, 1), TranslateBatches.microsoft(List(101) { "x" }).map { it.size })
    }
}
