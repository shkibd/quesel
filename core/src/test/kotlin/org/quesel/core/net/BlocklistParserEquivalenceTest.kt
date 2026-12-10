package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Review 3.3: the zero-allocation scanner must accept exactly the lines the old regex/split
 * parser accepted, in the same order.
 */
class BlocklistParserEquivalenceTest {

    /** The implementation this rewrite replaced, kept verbatim for comparison. */
    private object OldParser {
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

    private val random = Random(20261209)

    private fun label(): String {
        val length = 1 + random.nextInt(8)
        return buildString {
            repeat(length) { append("abcXYZ019_-".random(random)) }
        }
    }

    private fun host(): String {
        val labels = 1 + random.nextInt(4)
        return (0 until labels).joinToString(".") { label() }
    }

    private fun generatedText(): String {
        val builder = StringBuilder()
        repeat(250) {
            when (random.nextInt(13)) {
                0 -> builder.append("# comment ").append(random.nextInt(100))
                1 -> builder.append('!').append(" comment")
                2 -> builder.append("0.0.0.0 ").append(host())
                3 -> builder.append("127.0.0.1\t").append(host()).append(" # inline comment")
                4 -> builder.append("||").append(host()).append('^')
                5 -> builder.append("||").append(host())
                6 -> builder.append(host())
                7 -> builder.append("@@||").append(host()).append('^')
                8 -> builder.append(host()).append("##.banner")
                9 -> builder.append("https://").append(host()).append("/path")
                10 -> builder.append("bad ").append(host())
                11 -> builder.append(host().uppercase()).append('.')
                12 -> builder.append("0.0.0.0")
            }
            builder.append(if (random.nextBoolean()) "\r\n" else "\n")
        }
        return builder.toString()
    }

    @Test
    fun generatedListsParseLikeTheOldParser() {
        repeat(40) {
            val text = generatedText()
            assertEquals(
                "line order for list $it",
                OldParser.parse(text).toList(),
                BlocklistParser.parse(text).toList(),
            )
        }
    }

    @Test
    fun largeListsParseLikeTheOldParser() {
        val text = StringBuilder(100_000 * 30)
        for (index in 0 until 100_000) text.append("0.0.0.0 ads").append(index).append(".tracker").append(index % 1000).append(".example\n")
        val raw = text.toString()
        val oldStart = System.nanoTime()
        val old = OldParser.parse(raw)
        val oldNanos = System.nanoTime() - oldStart
        val newStart = System.nanoTime()
        val new = BlocklistParser.parse(raw)
        val newNanos = System.nanoTime() - newStart
        assertEquals(100_000, old.size)
        assertEquals(old.toList(), new.toList())
        println("100k lines: old=${oldNanos / 1_000_000} ms new=${newNanos / 1_000_000} ms")
    }

    @Test
    fun fixedEdgeCasesParseLikeTheOldParser() {
        val cases = listOf(
            "",
            "\r\n\r\n",
            "# only a comment\n! another\n",
            "0.0.0.0 ads.example.com",
            "0.0.0.0    tracker.example.org\t# tail",
            "127.0.0.1\t\tMixed.Example.COM.\r\n",
            "plain.example.net\n||adblock.example.com^\n",
            "||unterminated.example.com\n@@||exception.example.com^\n",
            "example.com##.banner\n0.0.0.0\n0.0.0.0 127.0.0.1\n",
            "0.0.0.0 localhost\nhttps://example.com/path\nbad host name\n",
            "_dmarc.example.com\nxn--bcher-kva.example\n",
            "0.0.0.0 a.b.c # one\n0.0.0.0 a.b.c # two\n",
            "0.0.0.0 1.2.3.4\n1.2.3.4\n",
            "||host^ # end\n||under_score.example^\n",
            "0.0.0.0 \u00E9.example.com\n0.0.0.0 stra\u00DFe.example\n",
            "0.0.0.0 " + "a".repeat(63) + ".com\n0.0.0.0 " + "a".repeat(64) + ".com\n",
            "0.0.0.0 " + "a.".repeat(126) + "com\n",
        )
        for (text in cases) {
            assertEquals("for '${text.take(60)}'", OldParser.parse(text).toList(), BlocklistParser.parse(text).toList())
        }
    }
}
