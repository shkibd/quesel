package org.quesel.core.verify.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.net.ProviderUrls

/**
 * Independent verification of the two server values that are interpolated into provider URLs
 * (review finding 1.7): Google's consent redirect host and TinEye's query hash.
 */
class ProviderUrlsVerifyTest {
    // ---- Google consent hosts ----

    @Test
    fun realGoogleConsentHostsAreAccepted() {
        for (host in listOf(
            "consent.google.com", "consent.google.de", "consent.google.fr", "consent.google.co.uk",
            "consent.google.com.br", "consent.google.com.au", "consent.google.co.jp", "consent.google.co.in",
            "consent.google.com.mx", "consent.google.cn", "consent.google.com.tw", "consent.google.co.za",
            "consent.google.cat", "consent.youtube.com", "consent.youtube.de", "consent.youtube.co.uk",
        )) assertTrue("$host must be a Google consent host", ProviderUrls.isGoogleConsent(host))
    }

    @Test
    fun consentHostIsCaseInsensitive() {
        assertTrue(ProviderUrls.isGoogleConsent("CONSENT.GOOGLE.COM"))
        assertTrue(ProviderUrls.isGoogleConsent("Consent.Google.Co.Uk"))
    }

    @Test
    fun lookAlikeConsentHostsAreRejected() {
        for (host in listOf(
            "consent.google.com.evil.net", "consent.google.evil.com", "consent.google.com.evil",
            "consent.youtube.evil.com", "consent.youtube.com.example.net",
            "xconsent.google.com", "consent.google.comX", "consent-google.com", "consent.google",
            "google.com", "consent.example.com", "evil.net", "", "consent.google.com.",
        )) assertFalse("$host must not pass as a Google consent host", ProviderUrls.isGoogleConsent(host))
    }

    /**
     * YouTube has consent hosts of the same Google family; the upload flow can answer with one
     * of them, so the rule covers both names.
     */
    @Test
    fun consentYoutubeIsTheSameGoogleFamily() {
        assertTrue(ProviderUrls.isGoogleConsent("consent.youtube.com"))
        assertTrue(ProviderUrls.isGoogleConsent("consent.youtube.de"))
    }

    // ---- TinEye query hash ----

    @Test
    fun hexHashesAreAcceptedVerbatim() {
        assertEquals("0aB9fE", ProviderUrls.tinEyeHash("0aB9fE"))
        assertEquals("abcdef0123456789", ProviderUrls.tinEyeHash("abcdef0123456789"))
        assertEquals("a", ProviderUrls.tinEyeHash("a"))
        assertEquals("a".repeat(128), ProviderUrls.tinEyeHash("a".repeat(128)))
    }

    @Test
    fun anythingThatCouldAddToThePathOrQueryIsRejected() {
        for (bad in listOf(
            "", "abc/../../x", "../x", "abc?q=1", "abc#frag", "abc def", "abc%2f", "abc.", "abc-123",
            "abc_123", "abc:", "0a-b", "é", "x".repeat(129), "abc+def", "abc;def",
        )) assertNull("hash must be rejected: '$bad'", ProviderUrls.tinEyeHash(bad))
    }
}
