package org.quesel.core.net

import java.io.Reader
import java.io.StringReader
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/** The Reader form must accept exactly the hosts the String form accepts, in the same order. */
class BlocklistStreamingTest {
    private val random = Random(20261211)

    /** Returns at most three characters per read, so lines and CRLF pairs split across reads. */
    private class TrickleReader(private val text: String) : Reader() {
        private var at = 0

        override fun read(cbuf: CharArray, off: Int, len: Int): Int {
            if (at >= text.length) return -1
            val count = minOf(1 + (at % 3), len, text.length - at)
            text.toCharArray(cbuf, off, at, at + count)
            at += count
            return count
        }

        override fun close() = Unit
    }

    /** Also returns 0 every third buffer read; the parser must fall back to read() and progress. */
    private class ZeroThenTrickleReader(private val text: String) : Reader() {
        private var at = 0
        private var calls = 0

        override fun read(cbuf: CharArray, off: Int, len: Int): Int {
            if (at >= text.length) return -1
            calls++
            if (calls % 3 == 0) return 0
            val count = minOf(1 + (at % 3), len, text.length - at)
            text.toCharArray(cbuf, off, at, at + count)
            at += count
            return count
        }

        override fun read(): Int {
            if (at >= text.length) return -1
            return text[at++].code
        }

        override fun close() = Unit
    }

    private fun stream(text: String, trickle: Boolean): List<String> {
        val out = ArrayList<String>()
        val reader: Reader = if (trickle) TrickleReader(text) else StringReader(text)
        BlocklistParser.parse(reader) { out.add(it) }
        return out
    }

    /** Parse(text) keeps the first occurrence of a duplicate, so compare after the same dedupe. */
    private fun assertSame(text: String) {
        val expected = BlocklistParser.parse(text).toList()
        assertEquals("whole text '${text.take(80)}'", expected, stream(text, trickle = false).distinct())
        assertEquals("trickled '${text.take(80)}'", expected, stream(text, trickle = true).distinct())
    }

    @Test
    fun fixedEdgeCasesStreamLikeParse() {
        val cases = listOf(
            "",
            "\n",
            "\r",
            "\r\n",
            "\r\n\r\n",
            "# only a comment\n! another\n",
            "0.0.0.0 ads.example.com",
            "0.0.0.0 ads.example.com\n",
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
            "0.0.0.0 " + "a.".repeat(127) + "com\n",
            "a.example.com\rb.example.com\r\nc.example.com\nd.example.com",
            "\r\r\n\n\r",
            "||host^ # end\n||broken.example.com\n",
            "0.0.0.0 \u0000.example.com\n\u0000.example.com\n",
            // A long line is accepted by parse when a short second token follows a long whitespace
            // run, so the streaming form must not cap line length.
            "0.0.0.0 " + " ".repeat(5000) + "longline.example.com\n",
            "0.0.0.0 short.example.com " + " ".repeat(5000) + "\n",
            "a".repeat(5000) + ".example\n",
        )
        for (text in cases) assertSame(text)
    }

    @Test
    fun randomListsStreamLikeParseWithEveryLineEnd() {
        repeat(20) {
            val builder = StringBuilder()
            repeat(300) { line ->
                when (random.nextInt(14)) {
                    0 -> builder.append("# comment ").append(random.nextInt(100))
                    1 -> builder.append('!').append(" comment")
                    2 -> builder.append("0.0.0.0 ").append(host(line))
                    3 -> builder.append("127.0.0.1\t").append(host(line)).append(" # inline comment")
                    4 -> builder.append("||").append(host(line)).append('^')
                    5 -> builder.append("||").append(host(line))
                    6 -> builder.append(host(line))
                    7 -> builder.append("@@||").append(host(line)).append('^')
                    8 -> builder.append(host(line)).append("##.banner")
                    9 -> builder.append("https://").append(host(line)).append("/path")
                    10 -> builder.append("bad ").append(host(line))
                    11 -> builder.append(host(line).uppercase()).append('.')
                    12 -> builder.append("0.0.0.0")
                    else -> builder.append("  ").append(host(line)).append("  ")
                }
                when (random.nextInt(6)) {
                    0 -> builder.append("\r\n")
                    1 -> builder.append('\r')
                    else -> builder.append('\n')
                }
            }
            val text = builder.toString()
            // Every line id is unique, so the accepted hosts are unique and the stream must match
            // parse(text) exactly, before and after dropping the final terminator.
            for (sample in listOf(text, text.dropLast(1))) {
                val expected = BlocklistParser.parse(sample).toList()
                assertEquals("stream '${sample.take(80)}'", expected, stream(sample, trickle = false))
                assertEquals("trickle '${sample.take(80)}'", expected, stream(sample, trickle = true))
            }
        }
    }

    @Test
    fun duplicatesArriveOncePerLineAndParseKeepsTheFirstOrder() {
        val text = "b.example.com\na.example.com\nb.example.com\n"
        assertEquals(
            listOf("b.example.com", "a.example.com", "b.example.com"),
            stream(text, trickle = false),
        )
        assertEquals(listOf("b.example.com", "a.example.com"), BlocklistParser.parse(text).toList())
        assertSame("b.example.com\r\na.example.com\rb.example.com\n")
    }

    @Test
    fun aReaderReturningZeroDoesNotSpin() {
        val text = "a.example.com\r\nb.example.com\r\rc.example.com\nd.example.com"
        val out = ArrayList<String>()
        BlocklistParser.parse(ZeroThenTrickleReader(text)) { out.add(it) }
        assertEquals(BlocklistParser.parse(text).toList(), out)
    }

    private fun label(): String {
        val length = 1 + random.nextInt(8)
        return buildString {
            repeat(length) { append("abcXYZ019_-".random(random)) }
        }
    }

    private fun host(id: Int): String {
        val labels = 1 + random.nextInt(4)
        return "h$id." + (0 until labels).joinToString(".") { label() }
    }
}
