package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class TranslationFallbackTest {
    @Test
    fun theFirstSuccessStopsTheChain() {
        val tried = ArrayList<String>()
        val result = TranslationFallback.first(listOf("one", "two"), { false }) { engine ->
            tried += engine
            "$engine answered"
        }
        assertEquals("one answered", result)
        assertEquals(listOf("one"), tried)
    }

    @Test
    fun aFailedEngineFallsBackToTheNextOne() {
        val tried = ArrayList<String>()
        val result = TranslationFallback.first(listOf("one", "two"), { false }) { engine ->
            tried += engine
            if (engine == "one") throw IOException("down")
            "two answered"
        }
        assertEquals("two answered", result)
        assertEquals(listOf("one", "two"), tried)
    }

    @Test
    fun theLastFailureIsThrownWhenEveryEngineFails() {
        val failure = IOException("last")
        try {
            TranslationFallback.first(listOf("one", "two"), { false }) { engine ->
                throw if (engine == "one") IOException("first") else failure
            }
            fail("every engine failed")
        } catch (thrown: IOException) {
            assertSame(failure, thrown)
        }
    }

    @Test
    fun cancellationStopsBeforeTheNextEngine() {
        var cancelled = false
        val tried = ArrayList<String>()
        try {
            TranslationFallback.first(listOf("one", "two"), { cancelled }) { engine ->
                tried += engine
                cancelled = true
                throw IOException("interrupted by the user")
            }
            fail("the cancelled job must stop")
        } catch (expected: CancellationException) {
            assertEquals(listOf("one"), tried)
        }
    }

    @Test
    fun cancellationBeforeTheFirstEngineStartsNothing() {
        val tried = ArrayList<String>()
        try {
            TranslationFallback.first(listOf("one", "two"), { true }) { engine ->
                tried += engine
                "never"
            }
            fail("already cancelled")
        } catch (expected: CancellationException) {
            assertTrue(tried.isEmpty())
        }
    }

    @Test
    fun anEngineCancellationIsNotAFallback() {
        val tried = ArrayList<String>()
        try {
            TranslationFallback.first(listOf("one", "two"), { false }) { engine ->
                tried += engine
                throw CancellationException("engine cancelled")
            }
            fail("cancellation must end the chain")
        } catch (expected: CancellationException) {
            assertEquals(listOf("one"), tried)
        }
    }

    @Test
    fun anEmptyChainIsAnError() {
        try {
            TranslationFallback.first(emptyList<String>(), { false }) { "never" }
            fail("an empty chain has no answer")
        } catch (expected: IllegalStateException) {
            assertEquals("no translation engine", expected.message)
        }
    }
}
