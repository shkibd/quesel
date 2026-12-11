package org.quesel.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent checks of the error-classification specification from the verification brief.
 * Configuration errors make every request of a split batch fail; request-content errors do not.
 * One test per documented example keeps every decision visible when one of them fails.
 */
class VerifyLibreTranslateErrorsTest {

    private fun assertConfiguration(error: String) {
        assertTrue("expected a configuration error: \"$error\"", LibreTranslateErrors.isConfiguration(error))
    }

    private fun assertNotConfiguration(error: String) {
        assertFalse("expected a content error: \"$error\"", LibreTranslateErrors.isConfiguration(error))
    }

    // ---- invalid or missing API key: true ----

    @Test
    fun invalidApiKeyExampleIsConfiguration() = assertConfiguration("Invalid API key")

    @Test
    fun missingApiKeyIsConfiguration() = assertConfiguration("Missing API key")

    @Test
    fun apiKeyThatIsInvalidIsConfiguration() = assertConfiguration("The API key is invalid")

    @Test
    fun invalidApiKeyWithDetailIsConfiguration() = assertConfiguration("Invalid API key: abc123")

    @Test
    fun contactOperatorExampleIsConfiguration() =
        assertConfiguration("Please contact the server operator to get an API key")

    @Test
    fun visitToGetAKeyExampleIsConfiguration() =
        assertConfiguration("Visit https://libretranslate.com to get an API key")

    // ---- unsupported language: true ----

    @Test
    fun parenthesisedLanguageExampleIsConfiguration() =
        assertConfiguration("en (english) is not supported")

    @Test
    fun parenthesisedOtherLanguageIsConfiguration() =
        assertConfiguration("fr (french) is not supported")

    @Test
    fun languageCodeExampleIsConfiguration() =
        assertConfiguration("Language xx is not supported")

    @Test
    fun otherLanguageCodeIsConfiguration() =
        assertConfiguration("Language fr is not supported")

    @Test
    fun notASupportedLanguageExampleIsConfiguration() =
        assertConfiguration("zz is not a supported language")

    // ---- case-insensitivity of every documented example ----

    @Test
    fun invalidApiKeyIsCaseInsensitive() {
        assertConfiguration("INVALID API KEY")
        assertConfiguration("invalid api key")
        assertConfiguration("Invalid Api Key")
    }

    @Test
    fun missingApiKeyIsCaseInsensitive() = assertConfiguration("MISSING API KEY")

    @Test
    fun contactOperatorIsCaseInsensitive() =
        assertConfiguration("PLEASE CONTACT THE SERVER OPERATOR TO GET AN API KEY")

    @Test
    fun visitToGetAKeyIsCaseInsensitive() =
        assertConfiguration("VISIT HTTPS://LIBRETRANSLATE.COM TO GET AN API KEY")

    @Test
    fun parenthesisedLanguageIsCaseInsensitive() =
        assertConfiguration("EN (ENGLISH) IS NOT SUPPORTED")

    @Test
    fun languageCodeIsCaseInsensitive() =
        assertConfiguration("Language XX Is Not Supported")

    @Test
    fun otherLanguageCodeIsCaseInsensitive() =
        assertConfiguration("LANGUAGE FR IS NOT SUPPORTED")

    @Test
    fun notASupportedLanguageIsCaseInsensitive() =
        assertConfiguration("ZZ IS NOT A SUPPORTED LANGUAGE")

    // ---- request content: false ----

    @Test
    fun missingQParameterIsNotConfiguration() =
        assertNotConfiguration("Invalid request: missing q parameter")

    @Test
    fun missingQParameterReorderedIsNotConfiguration() =
        assertNotConfiguration("Invalid request: q parameter is missing")

    @Test
    fun tooManyCharactersIsNotConfiguration() =
        assertNotConfiguration("Too many characters")

    @Test
    fun emptyErrorIsNotConfiguration() = assertNotConfiguration("")

    @Test
    fun blankErrorIsNotConfiguration() = assertNotConfiguration("   ")

    @Test
    fun unsupportedFormatIsNotConfiguration() =
        assertNotConfiguration("The provided format is not supported")
}
