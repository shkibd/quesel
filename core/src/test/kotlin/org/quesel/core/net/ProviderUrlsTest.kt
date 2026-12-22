package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderUrlsTest {
    @Test
    fun tinEyeHashIsHexOnly() {
        assertEquals("0aB9fE", ProviderUrls.tinEyeHash("0aB9fE"))
        assertNull(ProviderUrls.tinEyeHash(""))
        assertNull(ProviderUrls.tinEyeHash("abc/../../x"))
        assertNull(ProviderUrls.tinEyeHash("abc?q=1"))
        assertNull(ProviderUrls.tinEyeHash("abc def"))
        assertNull(ProviderUrls.tinEyeHash("x".repeat(129)))
    }

    @Test
    fun googleConsentHostIsAGoogleFamilyDomain() {
        assertTrue(ProviderUrls.isGoogleConsent("consent.google.com"))
        assertTrue(ProviderUrls.isGoogleConsent("consent.google.de"))
        assertTrue(ProviderUrls.isGoogleConsent("consent.google.co.uk"))
        assertTrue(ProviderUrls.isGoogleConsent("consent.google.cat"))
        assertFalse("not Google's own ending", ProviderUrls.isGoogleConsent("consent.google.xyz"))
        assertTrue(ProviderUrls.isGoogleConsent("consent.youtube.com"))
        assertTrue(ProviderUrls.isGoogleConsent("consent.youtube.de"))
        assertTrue(ProviderUrls.isGoogleConsent("consent.youtube.co.uk"))
        assertTrue(ProviderUrls.isGoogleConsent("CONSENT.GOOGLE.COM"))
        assertFalse(ProviderUrls.isGoogleConsent("consent.google.com.example.net"))
        assertFalse(ProviderUrls.isGoogleConsent("consent.google.evil.com"))
        assertFalse(ProviderUrls.isGoogleConsent("consent.youtube.evil.com"))
        assertFalse(ProviderUrls.isGoogleConsent("consent.youtube.com.example.net"))
        assertFalse(ProviderUrls.isGoogleConsent("consent.example.com"))
        assertFalse(ProviderUrls.isGoogleConsent("google.com"))
    }

    @Test
    fun imageUploadRedirectsMustBeHttpsOnTheProvidersOwnDomain() {
        assertTrue(ProviderUrls.isGoogleResult("https://lens.google.com/search?p=abc"))
        assertTrue(ProviderUrls.isGoogleResult("https://www.google.co.uk/search?vsrid=1"))
        assertTrue(ProviderUrls.isGoogleResult("https://www.google.cat/search?vsrid=1"))
        assertFalse(ProviderUrls.isGoogleResult("https://www.google.xyz/search?vsrid=1"))
        assertTrue(ProviderUrls.isGoogleResult("HTTPS://LENS.GOOGLE.COM/x"))
        assertFalse(ProviderUrls.isGoogleResult("http://lens.google.com/search"))
        assertFalse(ProviderUrls.isGoogleResult("http://127.0.0.1/search"))
        assertFalse(ProviderUrls.isGoogleResult("https://192.168.1.10/search"))
        assertFalse(ProviderUrls.isGoogleResult("https://lens.google.com.evil.example/x"))
        assertFalse(ProviderUrls.isGoogleResult("https://evilgoogle.com/x"))
        assertFalse(ProviderUrls.isGoogleResult("https://lens.google.com@evil.example/x"))
        assertFalse(ProviderUrls.isGoogleResult("/search?p=1"))
        assertFalse(ProviderUrls.isGoogleResult("https://lens google.com/"))

        assertTrue(ProviderUrls.isBingResult("https://www.bing.com/images/search?insightsToken=1"))
        assertFalse(ProviderUrls.isBingResult("http://www.bing.com/images/search?insightsToken=1"))
        assertFalse(ProviderUrls.isBingResult("https://evil.example/?insightsToken=1"))
        assertFalse(ProviderUrls.isBingResult("https://bing.com.evil.example/?insightsToken=1"))
        assertFalse(ProviderUrls.isBingResult("https://www.bing.com@evil.example/?insightsToken=1"))
    }
}
