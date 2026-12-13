package org.quesel.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticTranslationTest {
    private val action = AutomaticTranslation()

    @Test
    fun earlyTextWaitsForTheSettledRead() {
        assertFalse(action.take(settled = false))
        assertFalse(action.take(settled = false))
        // The tolerated early answers do not spend it.
        assertTrue(action.take(settled = true))
    }

    @Test
    fun aReanswerDoesNotSendOrRecordAgain() {
        assertTrue(action.take(settled = true))
        assertFalse(action.take(settled = true))
    }

    @Test
    fun aNewRunIsDueAgain() {
        assertTrue(action.take(settled = true))
        action.reset()
        assertTrue(action.take(settled = true))
    }

    @Test
    fun anEarlyAnswerOfANewRunStillWaits() {
        assertTrue(action.take(settled = true))
        action.reset()
        assertFalse(action.take(settled = false))
        assertTrue(action.take(settled = true))
    }
}
