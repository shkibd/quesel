package org.quesel.core.verify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.quesel.core.net.BlocklistParser
import org.quesel.core.net.HostSet
import kotlin.random.Random

/**
 * Independent verification of the 5.3/3.3 blocklist rewrite: the scanner must accept exactly
 * the lines the base parser accepted, and the compact set must block exactly what the base
 * `Blocklist.blocks` suffix loop blocked.
 */
class BlocklistVerifyTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** `BlocklistParser` at 0e8c998, kept verbatim. */
    private object BaseParser {
        private val HOSTS_PREFIXES = setOf("0.0.0.0", "127.0.0.1")
        private val WHITESPACE = Regex("\\s+")

        fun parse(text: String): Set<String> {
            val hosts = LinkedHashSet<String>()
            for (raw in text.lineSequence()) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue
                val line = trimmed.substringBefore(" #").substringBefore("\t#").trim()
                if (line.isEmpty()) continue
                val host = when {
                    line.startsWith("||") -> line.takeIf { it.endsWith("^") }?.removePrefix("||")?.dropLast(1)
                    else -> {
                        val tokens = line.split(WHITESPACE)
                        when {
                            tokens.size == 1 -> tokens[0]
                            tokens.size >= 2 && tokens[0] in HOSTS_PREFIXES -> tokens[1]
                            else -> null
                        }
                    }
                } ?: continue
                normalized(host)?.let { hosts.add(it) }
            }
            return hosts
        }

        private fun normalized(raw: String): String? {
            val host = raw.trim().removeSuffix(".").lowercase()
            if (host.isEmpty() || host.length > 253) return null
            val labels = host.split('.')
            if (labels.size < 2) return null
            if (labels.any { it.isEmpty() || it.length > 63 }) return null
            if (labels.any { label -> label.any { !(it.isLetterOrDigit() || it == '-' || it == '_') } }) return null
            if (labels.last().all { it.isDigit() }) return null
            return host
        }
    }

    /** The host loop of `Blocklist.blocks` at 0e8c998, without the Android `Uri` around it. */
    private fun baseBlocks(hosts: Set<String>, query: String): Boolean {
        var h = query.lowercase()
        while (true) {
            if (h in hosts) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }

    private fun hostsFileSample(): String = buildString {
        append("# comment\n")
        append("! adblock comment\n")
        append("0.0.0.0 ads.example.com\n")
        append("127.0.0.1 tracker.example.org # tail\n")
        append("0.0.0.0    spaced.example.net\t# tab tail\n")
        append("plain.example.com\n")
        append("plain.example.com\r\n")
        append("||adblock.example.com^\n")
        append("||unterminated.example.com\n")
        append("||with_options.example.com^${'$'}third-party\n")
        append("||with_option_space.example.com^ ${'$'}third-party\n")
        append("@@||exception.example.com^\n")
        append("example.com##.banner\n")
        append("0.0.0.0\n")
        append("0.0.0.0 127.0.0.1\n")
        append("::  ipv6host.example.com\n")
        append("::1 localhost\n")
        append("0.0.0.0 localhost\n")
        append("https://url.example.com/path\n")
        append("bad host name\n")
        append("_dmarc.underscore.example.com\n")
        append("xn--bcher-kva.example\n")
        append("UPPER.CASE.Example.COM.\n")
        append("0.0.0.0 " + "a".repeat(63) + ".com\n")
        append("0.0.0.0 " + "a".repeat(64) + ".com\n")
        append("0.0.0.0 " + "a.".repeat(126) + "com\n")
        append("0.0.0.0 " + "a".repeat(62) + ".example\n")
        append("\t0.0.0.0\t\ttabbed.example.com\t\n")
        append("0.0.0.0 example.com # inline # second\n")
        append("#\n")
        append("!\n")
        append("\n")
        append("   \t  \n")
    }

    @Test
    fun parserMatchesTheBaseOnEveryAcceptedLineFormat() {
        val text = hostsFileSample()
        assertEquals(BaseParser.parse(text).toList(), BlocklistParser.parse(text).toList())
        assertEquals(BaseParser.parse(text), BlocklistParser.parse(text))
        // Trailing line ends: LF, CRLF, CR, alone and mixed.
        for (ends in listOf("\n", "\r\n", "\r")) {
            val mixed = "0.0.0.0 a.example.com${ends}0.0.0.0 b.example.com${ends}plain.example.net$ends"
            assertEquals(ends.toString(), BaseParser.parse(mixed), BlocklistParser.parse(mixed))
        }
        // A UTF-8 BOM is not whitespace for either trim; it makes the line invalid in both.
        for (bom in listOf("\uFEFF0.0.0.0 bom.example.com\n", "\uFEFFbom.example.com\n", "0.0.0.0 bom.example.com\n\uFEFFbom2.example.com\n")) {
            assertEquals("BOM case '${bom.replace("\uFEFF", "<BOM>")}'", BaseParser.parse(bom), BlocklistParser.parse(bom))
        }
    }

    @Test
    fun parserMatchesTheBaseOnGeneratedLists() {
        val random = Random(20261209)
        repeat(200) {
            val text = StringBuilder()
            repeat(80) {
                when (random.nextInt(12)) {
                    0 -> text.append("# ").append(random.nextInt(1000))
                    1 -> text.append('!').append(random.nextInt(1000))
                    2 -> text.append("0.0.0.0 ").append(randomHost(random))
                    3 -> text.append("127.0.0.1\t").append(randomHost(random)).append(" # note")
                    4 -> text.append("||").append(randomHost(random)).append('^')
                    5 -> text.append("||").append(randomHost(random))
                    6 -> text.append(randomHost(random))
                    7 -> text.append("@@||").append(randomHost(random)).append('^')
                    8 -> text.append(randomHost(random)).append("##.ad")
                    9 -> text.append("https://").append(randomHost(random)).append("/x")
                    10 -> text.append("bad ").append(randomHost(random))
                    else -> text.append(randomHost(random).uppercase()).append('.')
                }
                text.append(
                    when (random.nextInt(4)) {
                        0 -> "\r\n"
                        1 -> "\r"
                        else -> "\n"
                    },
                )
            }
            val raw = text.toString()
            assertEquals("generated list $it", BaseParser.parse(raw).toList(), BlocklistParser.parse(raw).toList())
        }
    }

    @Test
    fun unicodeSeparatorsAreNotTokenBreaksLikeTheBaseRegex() {
        // Java's regex \s is ASCII; the scanner splits tokens on the same set, so a Unicode
        // separator inside an address/host line leaves one invalid token in both parsers.
        for (separator in listOf('\u001C', '\u001D', '\u001E', '\u001F', '\u2000', '\u2028', '\u2029', '\u1680')) {
            val line = "0.0.0.0${separator}example.com"
            assertEquals("base for U+${separator.code.toString(16)}", emptySet<String>(), BaseParser.parse(line))
            assertEquals(
                "new for U+${separator.code.toString(16)}",
                emptySet<String>(),
                BlocklistParser.parse(line),
            )
        }
    }

    @Test
    fun compactSetBlocksExactlyWhatTheBaseSuffixLoopBlocked() {
        val random = Random(20261210)
        val hosts = HashSet<String>()
        repeat(4000) {
            hosts.add(randomHost(random))
        }
        // The base list also merged the free-text extra hosts, which are normalized hosts too.
        hosts.add("www.example.com")
        hosts.add("example.com")
        hosts.add("notexample.com")
        hosts.add("_dmarc.example.com")
        hosts.add("xn--bcher-kva.example")
        hosts.add("xn--caf-dma.example")
        val compact = HostSet.of(hosts)
        assertEquals(hosts.size, compact.size)

        val probes = ArrayList<String>()
        for (host in hosts) {
            probes.add(host)
            probes.add(host.uppercase())
            probes.add("www.$host")
            probes.add("a.b.$host")
            probes.add(host.substringAfter('.'))
            probes.add("not$host")
            probes.add("$host.evil")
            probes.add("$host.")
            probes.add(".$host")
            probes.add("$host:8080")
            probes.add("")
            probes.add("one-label")
            probes.add("com")
            probes.add("1.2.3.4")
            probes.add("::1")
            probes.add("0.0.0.0")
            probes.add("a".repeat(63) + ".example")
            probes.add("a".repeat(64) + ".example")
            probes.add("a".repeat(300) + ".com")
        }
        probes.add("notexample.com")
        probes.add("example.com")
        probes.add("www.example.com")
        probes.add("deep.www.example.com")
        repeat(4000) { probes.add(randomHost(random)) }
        for (probe in probes) {
            assertEquals("old/new disagree for '$probe'", baseBlocks(hosts, probe), compact.matches(probe.lowercase()))
        }
    }

    @Test
    fun compactSetMatchesParentDomainsDownToTwoLabelsOnly() {
        val compact = HostSet.of(listOf("b.com", "c.d.example"))
        assertTrue(compact.matches("b.com"))
        assertTrue(compact.matches("a.b.com"))
        assertTrue(compact.matches("x.y.b.com"))
        assertTrue(compact.matches("c.d.example"))
        assertTrue(compact.matches("z.c.d.example"))
        // "com" itself is checked and misses, then the loop stops at one label like the base.
        assertTrue(!compact.matches("com"))
        assertTrue(!compact.matches("example"))
        assertTrue(!compact.matches("d.example"))
        assertTrue(!compact.matches("notb.com"))
        assertTrue(!compact.matches("ab.com"))
        assertTrue(!compact.matches(""))
        // A trailing dot makes every suffix different, exactly like the base loop.
        assertTrue(!compact.matches("a.b.com."))
    }

    @Test
    fun cacheRoundTripsAndRejectsStaleTruncatedAndEmptyFiles() {
        val hosts = listOf("ads.example.com", "tracker.example.org", "unico.de.example", "xn--bcher-kva.example")
        val set = HostSet.of(hosts)
        val file = folder.newFile("hosts.bin")
        set.write(file, "stamp-1")
        val loaded = HostSet.read(file, "stamp-1")
        assertNotNull(loaded)
        assertEquals(set.toSet(), loaded?.toSet())
        for (host in hosts) assertTrue(loaded?.matches(host) == true)
        assertNull("a changed stamp must rebuild", HostSet.read(file, "stamp-2"))

        val bytes = file.readBytes()
        for (cut in 1..minOf(bytes.size - 1, 40)) {
            val truncated = folder.newFile("truncated-$cut.bin")
            truncated.writeBytes(bytes.copyOf(bytes.size - cut))
            assertNull("truncation of $cut bytes must be ignored", HostSet.read(truncated, "stamp-1"))
        }
        val half = folder.newFile("half.bin")
        half.writeBytes(bytes.copyOf(bytes.size / 2))
        assertNull(HostSet.read(half, "stamp-1"))
        val empty = folder.newFile("empty.bin")
        empty.writeBytes(ByteArray(0))
        assertNull(HostSet.read(empty, "stamp-1"))
        assertNull(HostSet.read(folder.newFile("missing.bin"), "stamp-1"))
    }

    @Test
    fun aCorruptByteInTheDataRegionIsRejectedAndRebuilt() {
        // A corrupt cache must fall back to a rebuild. The header carries a CRC32 of the offsets
        // and host bytes, so a flipped byte anywhere in either is rejected by `read`.
        val host = "ads.example.com"
        val set = HostSet.of(listOf(host, "tracker.example.org"))
        val file = folder.newFile("corrupt.bin")
        set.write(file, "stamp")
        assertNotNull("the uncorrupted cache reads", HostSet.read(file, "stamp"))
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
        file.writeBytes(bytes)
        assertNull("a data-corrupt cache must be rebuilt", HostSet.read(file, "stamp"))
    }

    @Test
    fun unicodeAndPunycodeHostsMatchLikeTheBase() {
        // The app lowercases the Uri host; the parser lowercases the listed names. Both must agree
        // for IDN names, punycode and supplementary-plane letters.
        val listed = setOf("münchen.example", "xn--bcher-kva.example", "𐐨.example", "straße.example")
        val compact = HostSet.of(listed)
        for (host in listed) {
            assertTrue("exact $host", baseBlocks(listed, host))
            assertTrue("compact $host", compact.matches(host))
            val upper = host.uppercase()
            assertEquals("uppercase '$upper'", baseBlocks(listed, upper), compact.matches(upper.lowercase()))
            assertTrue("subdomain $host", compact.matches("www.$host"))
        }
        assertTrue(!compact.matches("munchen.example"))
        assertTrue(!compact.matches("strasse.example"))
    }

    private fun randomHost(random: Random): String {
        val labels = 2 + random.nextInt(3)
        return (0 until labels).joinToString(".") { randomLabel(random) }
    }

    private fun randomLabel(random: Random): String {
        val length = 1 + random.nextInt(10)
        return buildString {
            repeat(length) {
                append("abcXYZ019_-".random(random))
            }
        }
    }
}
