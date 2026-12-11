package org.quesel.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLinksTest {
    @Test
    fun absoluteHttpAddressesWithAHostAreAccepted() {
        for (u in listOf(
            "http://example.com", "https://example.com/path?q=1#frag", "HTTPS://EXAMPLE.COM",
            "http://localhost:8080/x", "https://user:pass@example.com/x", "http://[::1]:8080/",
            "https://a.b", "http://192.168.1.2/",
        )) assertTrue(u, WebLinks.isHttpUrl(u))
    }

    @Test
    fun hostlessAndOtherSchemesAreRejected() {
        for (u in listOf(
            "", "https:///foo", "http:evil", "https://", "http://", "example.com", "ftp://example.com",
            "https://:8080/x", "https://user@/x", "http://?q", "http://#frag", " http://example.com",
            "http://[::1", "http:/example.com",
        )) assertFalse(u, WebLinks.isHttpUrl(u))
    }
}
