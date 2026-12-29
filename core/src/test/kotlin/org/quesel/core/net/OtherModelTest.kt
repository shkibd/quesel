package org.quesel.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OtherModelTest {
    @Test fun aLanguageThatResemblesTheTextIsTried() {
        assertTrue(OtherModel.fits(60, mapOf("cs" to 0.55f, "pl" to 0.3f, "sk" to 0.1f), "pl"))
    }

    @Test fun anotherLanguageIsNot() {
        assertFalse(OtherModel.fits(60, mapOf("es" to 0.97f, "gl" to 0.02f), "de"))
        assertFalse(OtherModel.fits(60, mapOf("es" to 0.97f, "de" to 0.001f), "de"))
    }

    @Test fun aCaptionSaysTooLittleToRuleOneOut() {
        assertTrue(OtherModel.fits(8, mapOf("ms" to 0.9f), "de"))
    }

    @Test fun aTextWithoutAnAnswerIsTried() {
        assertTrue(OtherModel.fits(60, emptyMap(), "de"))
    }
}
