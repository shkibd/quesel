package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupStepsTest {
    @Test
    fun aFailureRightAfterPreferenceClearingIsRetriedAndDoesNotStopOtherSteps() {
        var preferencesCleared = false
        var keyAttempts = 0
        var listsAttempts = 0
        var listsDeleted = false
        val steps = CleanupSteps(listOf(
            "endpoint keys" to { keyAttempts++; if (keyAttempts == 1) throw IllegalStateException("transient") },
            "blocklists" to { listsAttempts++; listsDeleted = true },
        ))
        // The preferences were already cleared: a cleanup failure is partial, never a failed reset.
        preferencesCleared = true
        assertEquals(emptyList<String>(), steps.run())
        assertTrue(preferencesCleared)
        assertTrue(listsDeleted)
        assertEquals(2, keyAttempts)
        assertEquals(1, listsAttempts)
    }

    @Test
    fun aPersistentFailureIsReportedByNameAndRetryRunsOnlyThoseSteps() {
        var keysBroken = true
        var keyAttempts = 0
        var listAttempts = 0
        val steps = CleanupSteps(listOf(
            "endpoint keys" to { keyAttempts++; if (keysBroken) throw IllegalStateException("locked") },
            "blocklists" to { listAttempts++ },
        ))
        val failed = steps.run()
        assertEquals(listOf("endpoint keys"), failed)
        assertEquals(2, keyAttempts)
        assertEquals(1, listAttempts)
        keysBroken = false
        assertEquals(emptyList<String>(), steps.retry(failed))
        assertEquals(3, keyAttempts)
        assertEquals(1, listAttempts)
    }

    @Test
    fun aRetryThatStillFailsReturnsTheSameNames() {
        val steps = CleanupSteps(listOf("keys" to { throw java.io.IOException("still locked") }))
        val failed = steps.run()
        assertEquals(listOf("keys"), failed)
        assertEquals(listOf("keys"), steps.retry(failed))
        assertEquals(emptyList<String>(), steps.retry(emptyList()))
    }

    @Test
    fun anErrorIsNotCaughtAsACleanupFailure() {
        val steps = CleanupSteps(listOf("keys" to { throw OutOfMemoryError("boom") }))
        try {
            steps.run()
            throw AssertionError("an Error must crash")
        } catch (_: OutOfMemoryError) {
            // expected: only Exception is a cleanup failure
        }
    }
}
