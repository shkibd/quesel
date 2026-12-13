package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

/**
 * Review 6 item 2: blocks are published as they arrive, and a failed attempt's blocks are taken
 * back, so a failed cloud group can never stay on screen beside a fallback that skips its block.
 */
class TranslationAttemptTest {
    private val texts = listOf("Привет", "Hallo")
    private val groups = TranslationGroups.split(listOf("ru", "de"), "ru", "en")

    @Test
    fun aFailedCloudLeavesNoAnswerForTheFallbackToKeep() {
        val slots = arrayOfNulls<String>(texts.size)
        val writes = ArrayList<Pair<Int, String>>()
        val out = TranslationAttempt.first(listOf("cloud", "local"), { false }, { index, text ->
            slots[index] = text
            writes += index to text
        }, { slots.fill(null) }) { engine, report ->
            if (engine == "cloud") {
                // The page's Russian group succeeds; the German group the provider detects fails.
                TranslationGroups.translate(texts, groups, report) { source, batch ->
                    if (source == null) throw IOException("second group down")
                    batch.map { "cloud:$it" }
                }
            } else {
                // A local engine with only German to English: the Russian block has no route.
                val local = texts.toMutableList()
                local[1] = "Hello"
                report(1, "Hello")
                local
            }
        }
        assertEquals(listOf("Привет", "Hello"), out)
        assertNull("the cloud's Russian answer must not stay in its slot", slots[0])
        assertEquals("Hello", slots[1])
        // The cloud's Russian block was shown while it ran, then taken back.
        assertEquals(listOf(0 to "cloud:Привет", 1 to "Hello"), writes)
    }

    @Test
    fun everyEngineFailingLeavesNothingShown() {
        val shown = HashMap<Int, String>()
        var retracts = 0
        try {
            TranslationAttempt.first(listOf("cloud", "local"), { false }, { index, text -> shown[index] = text }, { retracts++; shown.clear() }) { engine, report ->
                report(0, "partial $engine")
                throw IOException("$engine down")
            }
            fail("every engine failed")
        } catch (expected: IOException) {
            assertEquals("local down", expected.message)
        }
        assertTrue("a failed attempt's block is still shown", shown.isEmpty())
        assertEquals(2, retracts)
    }

    @Test
    fun onlyTheWinningAttemptStaysShown() {
        val writes = ArrayList<Pair<Int, String>>()
        val out = TranslationAttempt.first(listOf("one", "two"), { false }, { index, text -> writes += index to text }, { writes.clear() }) { engine, report ->
            if (engine == "one") {
                report(1, "one:1")
                report(0, "one:0")
                throw IOException("down")
            }
            report(1, "two:1")
            report(0, "two:0")
            "two answered"
        }
        assertEquals("two answered", out)
        assertEquals(listOf(1 to "two:1", 0 to "two:0"), writes)
    }

    @Test
    fun aCancelledAttemptStopsTheChainWithoutARetract() {
        val writes = ArrayList<Pair<Int, String>>()
        var retracted = false
        try {
            TranslationAttempt.first(listOf("one", "two"), { false }, { index, text -> writes += index to text }, { retracted = true }) { engine, report ->
                report(0, engine)
                throw CancellationException("superseded")
            }
            fail("cancellation must end the chain")
        } catch (expected: CancellationException) {
            assertEquals("superseded", expected.message)
        }
        assertEquals(listOf(0 to "one"), writes)
        assertTrue("superseded work is dropped by the caller, not retracted", !retracted)
    }

    @Test
    fun aFailureBeforeAnyBlockRetractsNothing() {
        var retracted = false
        val out = TranslationAttempt.first(listOf("one", "two"), { false }, { _, _ -> }, { retracted = true }) { engine, report ->
            if (engine == "one") throw IOException("down")
            report(0, "two:0"); "two answered"
        }
        assertEquals("two answered", out)
        assertTrue(!retracted)
    }
}
