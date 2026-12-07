package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlocklistParserTest {
    @Test
    fun readsHostsFilePlainAndAdblockLines() {
        val text = """
            # hosts file
            0.0.0.0 ads.example.com
            127.0.0.1 tracker.example.org # inline comment
            plain.example.net
            commented.example.org # inline comment
            ||adblock.example.com^
            ||not-terminated.example.com
            !
            @@||exception.example.com^
            example.com##.banner
            0.0.0.0
            0.0.0.0 127.0.0.1
            0.0.0.0 localhost
            https://example.com/path
            bad host name
        """.trimIndent()
        assertEquals(
            setOf("ads.example.com", "tracker.example.org", "plain.example.net", "commented.example.org", "adblock.example.com"),
            BlocklistParser.parse(text),
        )
    }

    @Test
    fun lowercasesAndDropsTrailingDots() {
        assertEquals(setOf("example.com"), BlocklistParser.parse("0.0.0.0 EXAMPLE.COM.\r\n"))
    }

    @Test
    fun rejectsIpAddressesAndSingleLabels() {
        val hosts = BlocklistParser.parse("1.2.3.4\n0.0.0.0 router\n")
        assertTrue(hosts.isEmpty())
    }

    @Test
    fun allowsUnderscoresAndPunycode() {
        val hosts = BlocklistParser.parse("_dmarc.example.com\nxn--bcher-kva.example\n")
        assertTrue("_dmarc.example.com" in hosts)
        assertTrue("xn--bcher-kva.example" in hosts)
        assertFalse("example" in hosts)
    }
}
