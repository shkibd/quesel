package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class WebHostsTest {
    private fun stays(url: String, strict: Boolean) = WebHosts.isProvider(url, strict, emptyList())

    @Test
    fun googlesOwnDomainsAreTheSameInBothModes() {
        for (strict in listOf(false, true)) {
            for (end in listOf("com", "de", "cat", "com.br", "co.uk"))
                assertEquals("google.$end strict=$strict", true, stays("https://www.google.$end/search?q=x", strict))
            for (end in listOf("xyz", "app", "dev", "com.evil", "cat.example"))
                assertEquals("google.$end strict=$strict", false, stays("https://www.google.$end/search?q=x", strict))
        }
    }

    @Test
    fun theSoundSearchPagesStayInThePanel() {
        for (strict in listOf(false, true)) {
            assertEquals(true, stays("https://aha-music.com/upload", strict))
            assertEquals(false, stays("https://notaha-music.com/upload", strict))
            assertEquals(false, stays("https://aha-music.com.example/upload", strict))
            assertEquals(true, stays("https://www.shazam.com/track/1/x", strict))
            assertEquals(false, stays("https://notshazam.com/track/1/x", strict))
        }
    }
}
