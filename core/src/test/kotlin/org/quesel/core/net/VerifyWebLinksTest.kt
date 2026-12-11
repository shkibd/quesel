package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.text.CodeText

/**
 * Independent checks of the web-link shape rule, the local-host name suffix rule and the
 * ISO-control-character scan, written from the specification only.
 */
class VerifyWebLinksTest {

    private fun acceptedUrl(url: String) =
        assertTrue("expected an http(s) URL: '$url'", WebLinks.isHttpUrl(url))

    private fun rejectedUrl(url: String) =
        assertFalse("expected not an http(s) URL: '$url'", WebLinks.isHttpUrl(url))

    private fun local(host: String) =
        assertTrue("expected a local host: '$host'", LocalHosts.isLocal(host))

    private fun remote(host: String) =
        assertFalse("expected not a local host: '$host'", LocalHosts.isLocal(host))

    private fun hasControl(payload: String) =
        assertTrue("expected control characters in '${shown(payload)}'", CodeText.hasControlCharacters(payload))

    private fun hasNoControl(payload: String) =
        assertFalse("expected no control characters in '${shown(payload)}'", CodeText.hasControlCharacters(payload))

    private fun shown(payload: String): String =
        payload.toCharArray().joinToString("") { c ->
            if (c.code in 0x20..0x7e) c.toString() else "\\u%04x".format(c.code)
        }

    @Test
    fun acceptsHttpAndHttpsSchemesInAnyCase() {
        for (url in listOf(
            "https://example.com",
            "HTTP://EXAMPLE.COM/a?b#c",
            "HtTpS://example.com/x",
            "hTtP://example.com",
            "https://example.com/",
            "http://a",
        )) acceptedUrl(url)
    }

    @Test
    fun acceptsUserInfoPortQueryAndFragment() {
        for (url in listOf(
            "https://user:pw@example.com:8443/x",
            "https://user@example.com",
            "https://@example.com/",
            "https://example.com:8443",
            "https://example.com:8443?q=1",
            "http://192.168.1.5:8888/search?q=a",
            "https://example.com?q=1",
            "https://example.com#frag",
            "https://example.com?",
            "https://example.com#",
        )) acceptedUrl(url)
    }

    @Test
    fun acceptsAuthorityUpToItsFirstTerminator() {
        for (url in listOf(
            "https://user@name@example.com/x",
            "https://example.com/path@x",
            "https://example.com?q=a@b",
            "https://example.com#a@b",
        )) acceptedUrl(url)
    }

    @Test
    fun acceptsBracketedIpv6Hosts() {
        for (url in listOf(
            "http://[::1]:8080/",
            "http://[fd00::5]/",
            "http://[::1]",
            "HTTP://[::1]/",
        )) acceptedUrl(url)
    }

    @Test
    fun rejectsOtherSchemesAndRelativeForms() {
        for (url in listOf(
            "ftp://example.com",
            "FTP://example.com",
            "javascript:alert(1)",
            "//example.com",
            "",
            "http:evil",
            "https:////example.com",
            "httpx://example.com",
            "httpsx://example.com",
            "https:/example.com",
            "http:/example.com",
        )) rejectedUrl(url)
    }

    @Test
    fun rejectsUrlsWithoutANonBlankHost() {
        for (url in listOf(
            "https:///foo",
            "https://",
            "https://?q=1",
            "https://#x",
            "http://",
            "https://user@/x",
            "http://user@/",
            "https://:443/",
            "http://user:pw@:443/",
            "https://@/x",
            "http://[]/",
            "http://::1/",
            "https:// /",
            "https://\t/",
        )) rejectedUrl(url)
    }

    @Test
    fun acceptsLocalhostAndSuffixNames() {
        for (host in listOf(
            "localhost",
            "LOCALHOST",
            "LocalHost",
            "printer.local",
            "Printer.Local",
            "x.local",
            "a.b.local",
            "NAS.LAN",
            "x.lan",
            "a.b.home.arpa",
            "a.home.arpa",
            "A.B.HOME.ARPA",
        )) local(host)
    }

    @Test
    fun rejectsNamesWithoutALabelBeforeTheSuffix() {
        for (host in listOf(
            "local",
            "lan",
            ".local",
            ".lan",
            ".home.arpa",
            "home.arpa",
            "x..local",
            "x..lan",
            "x..home.arpa",
        )) remote(host)
    }

    @Test
    fun rejectsSuffixLookAlikesAndOtherNames() {
        for (host in listOf(
            "evil.local.example.com",
            "printer.local.example.com",
            "notlocal",
            "mylan",
            "xlan",
            "localhost.example.com",
            "",
            " ",
        )) remote(host)
    }

    @Test
    fun acceptsPrivateAndLoopbackAddresses() {
        for (host in listOf(
            "10.0.0.1",
            "10.255.255.255",
            "127.0.0.1",
            "192.168.1.100",
            "192.168.0.0",
            "172.16.0.1",
            "172.31.255.255",
            "::1",
            "[::1]",
            "fc00::1",
            "[fd00::5]",
            "fd00::5",
            "[fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff]",
        )) local(host)
    }

    @Test
    fun rejectsPublicAddressesAndRangeBoundaries() {
        for (host in listOf(
            "8.8.8.8",
            "100.64.0.1",
            "11.0.0.1",
            "9.255.255.255",
            "126.255.255.255",
            "128.0.0.1",
            "192.167.255.255",
            "192.169.0.1",
            "172.15.255.255",
            "172.32.0.1",
            "0.0.0.0",
            "010.0.0.1",
            "256.0.0.1",
            "10.0.0.256",
            "10.0.0",
            "10.0.0.1.5",
            "::",
            "[::]",
            "[::2]",
            "[fe00::1]",
            "[2001:db8::1]",
            "[1:2:3:4:5:6:7:8]",
            "[gggg::1]",
            "[fe80::1]",
            "[::ffff:192.168.1.1]",
            "[::ffff:10.0.0.1]",
        )) remote(host)
    }

    @Test
    fun detectsTheListedControlCharacters() {
        for (payload in listOf("\n", "\r", "\t", "\u0000", "\u007f", "\u0085")) hasControl(payload)
    }

    @Test
    fun detectsControlCharactersInsideText() {
        for (payload in listOf(
            "a\nb",
            "a\rb",
            "a\tb",
            "a\u0000b",
            "a\u007fb",
            "a\u0085b",
            "😀\u0000",
        )) hasControl(payload)
    }

    @Test
    fun matchesTheIsoControlBoundariesExactly() {
        for (c in 0x00..0x20) {
            assertEquals(
                "U+%04X".format(c),
                c <= 0x1f,
                CodeText.hasControlCharacters(c.toChar().toString()),
            )
        }
        for (c in 0x7d..0xa0) {
            assertEquals(
                "U+%04X".format(c),
                c in 0x7f..0x9f,
                CodeText.hasControlCharacters(c.toChar().toString()),
            )
        }
    }

    @Test
    fun acceptsEmptyAndOrdinaryUnicodeText() {
        for (payload in listOf(
            "",
            "plain text",
            "é",
            "日本語",
            "😀",
            "a😀b",
            "𝄞",
            "שלום",
            "مرحبا",
            "שלום 😀 مرحبا",
            "a\u0020b",
            "a\u00a0b",
            "a\u2028b",
        )) hasNoControl(payload)
    }
}
