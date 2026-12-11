package org.quesel.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibreTranslateErrorsTest {
    @Test
    fun apiKeyProblemIsReportedOnce() {
        for (error in listOf(
            "Invalid API key", "API key required", "missing api_key", "API-Key is not valid",
            "The API key is incorrect", "API KEYS ARE MISSING",
        )) {
            assertTrue(error, LibreTranslateErrors.isConfiguration(error))
        }
    }

    @Test
    fun unsupportedLanguageIsReportedOnce() {
        for (error in listOf(
            "Invalid source language", "Invalid target language", "Target language is not supported",
            "Unsupported language pair", "That language is not available", "Language not found",
        )) {
            assertTrue(error, LibreTranslateErrors.isConfiguration(error))
        }
    }

    @Test
    fun batchShapeAndServerErrorsStillFallBackPerText() {
        for (error in listOf(
            "", "Invalid JSON", "Invalid request body", "Internal server error",
            "Language detection failed", "Translation failed", "The batch could not be translated",
        )) {
            assertFalse(error, LibreTranslateErrors.isConfiguration(error))
        }
    }
}
