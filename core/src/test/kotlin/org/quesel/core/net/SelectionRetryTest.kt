package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.settings.AfterSelection

class SelectionRetryTest {
    private val local = TranslationPlan.Local
    private val chain = TranslationPlan.Settings
    private val deepl = TranslationPlan.Provider("deepl")

    private fun decide(
        action: AfterSelection,
        plan: TranslationPlan? = null,
        current: TranslationPlan? = local,
        cloudOcr: Boolean = false,
    ) = SelectionRetry.afterInterruption(action, plan, current, cloudOcr)

    @Test
    fun theSameLocalPlanRunsAgainByItself() {
        assertEquals(RetryDecision.AUTOMATIC, decide(AfterSelection.TRANSLATE, local, local))
        assertEquals(RetryDecision.AUTOMATIC, decide(AfterSelection.TRANSLATE, chain, chain))
    }

    @Test
    fun aLocalPlanDoesNotBecomeACloudRetry() {
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TRANSLATE, local, deepl))
    }

    @Test
    fun aRemovedProviderNeedsRunAgain() {
        // The route no longer resolves the stored provider: another one, or none at all.
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TRANSLATE, deepl, TranslationPlan.Provider("google")))
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TRANSLATE, deepl, null))
    }

    @Test
    fun anOnlinePlanIsNotRepeatedWithoutATap() {
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TRANSLATE, deepl, deepl))
    }

    @Test
    fun anUnpinnedOrUploadingChainNeedsRunAgain() {
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TRANSLATE, null, null))
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TRANSLATE, chain, null))
    }

    @Test
    fun aCloudReadNeedsRunAgainButALocalOneDoesNot() {
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TEXT, null, local, cloudOcr = true))
        assertEquals(RetryDecision.AUTOMATIC, decide(AfterSelection.TEXT, null, local, cloudOcr = false))
    }

    @Test
    fun aTranslationWithACloudReadNeedsRunAgain() {
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.TRANSLATE, local, local, cloudOcr = true))
    }

    @Test
    fun anImageSearchIsNotRepeatedByItself() {
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.IMAGE, current = null))
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.SEARCH, current = null))
        assertEquals(RetryDecision.RUN_AGAIN, decide(AfterSelection.CHAT, current = null))
    }

    @Test
    fun aNoneActionKeepsThePanel() {
        assertEquals(RetryDecision.AUTOMATIC, decide(AfterSelection.NONE, current = null))
    }

    @Test
    fun aSourceChangeRerunsOnlyActionsThatReadTheScreen() {
        assertTrue(SelectionRetry.usesSource(AfterSelection.TEXT))
        assertTrue(SelectionRetry.usesSource(AfterSelection.TRANSLATE))
        assertFalse(SelectionRetry.usesSource(AfterSelection.IMAGE))
        assertFalse(SelectionRetry.usesSource(AfterSelection.NONE))
    }
}
