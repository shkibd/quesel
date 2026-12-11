package org.quesel.core.net

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.Reader
import kotlin.random.Random

/** Verbatim copy of HostList at HEAD~1, renamed; shared by the two verify tests. */
internal object VerifyOldHostList {
    private const val MAX_HOST = 253
    private const val MAX_LABEL = 63

    fun parse(text: String): Set<String> {
        val hosts = LinkedHashSet<String>()
        var lineStart = 0
        while (lineStart <= text.length) {
            var lineEnd = lineStart
            while (lineEnd < text.length && text[lineEnd] != '\n' && text[lineEnd] != '\r') lineEnd++
            host(text, lineStart, lineEnd)?.let { hosts.add(it) }
            if (lineEnd >= text.length) break
            lineStart = lineEnd + 1
            if (text[lineEnd] == '\r' && lineStart < text.length && text[lineStart] == '\n') lineStart++
        }
        return hosts
    }

    private fun host(text: String, rawStart: Int, rawEnd: Int): String? {
        var start = rawStart
        var end = rawEnd
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return null
        if (text[start] == '#' || text[start] == '!') return null
        var i = start
        while (i + 1 < end) {
            if ((text[i] == ' ' || text[i] == '\t') && text[i + 1] == '#') { end = i; break }
            i++
        }
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return null
        if (text[start] == '|' && start + 1 < end && text[start + 1] == '|' && text[end - 1] == '^') {
            return normalize(text, start + 2, end - 1)
        }
        var tokenEnd = start
        while (tokenEnd < end && !isAsciiSpace(text[tokenEnd])) tokenEnd++
        if (tokenEnd == end) return normalize(text, start, end)
        if (!isHostsAddress(text, start, tokenEnd)) return null
        var secondStart = tokenEnd
        while (secondStart < end && isAsciiSpace(text[secondStart])) secondStart++
        if (secondStart == end) return null
        var secondEnd = secondStart
        while (secondEnd < end && !isAsciiSpace(text[secondEnd])) secondEnd++
        return normalize(text, secondStart, secondEnd)
    }

    private fun isAsciiSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    private fun isHostsAddress(text: String, start: Int, end: Int): Boolean =
        (end - start == 7 && text.regionMatches(start, "0.0.0.0", 0, 7)) ||
            (end - start == 9 && text.regionMatches(start, "127.0.0.1", 0, 9))

    private fun normalize(text: String, from: Int, to: Int): String? {
        val host = text.substring(from, to).trim().removeSuffix(".").lowercase()
        if (host.isEmpty() || host.length > MAX_HOST) return null
        var labels = 1
        var labelLength = 0
        var lastDot = -1
        for (index in host.indices) {
            val c = host[index]
            if (c == '.') {
                if (labelLength == 0 || labelLength > MAX_LABEL) return null
                labels++
                labelLength = 0
                lastDot = index
            } else {
                if (!(c.isLetterOrDigit() || c == '-' || c == '_')) return null
                labelLength++
            }
        }
        if (labelLength == 0 || labelLength > MAX_LABEL) return null
        if (labels < 2) return null
        for (index in lastDot + 1 until host.length) if (!host[index].isDigit()) return host
        return null
    }
}

/**
 * Verifies the streaming parse against the parse(String) of HEAD~1, whose logic is copied below
 * verbatim (renamed). The streaming API may emit a host once per line, so the sink output is
 * compared both deduplicated (to the old set) and in line order (to per-line old parses).
 */
class VerifyHostStreamTest {

    /** A Reader that hands the parser at most [chunk] characters per read call. */
    private class ChunkReader(private val text: String, private val chunk: Int) : Reader() {
        private var position = 0

        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            if (position >= text.length) return -1
            val count = minOf(chunk, length, text.length - position)
            text.toCharArray(buffer, offset, position, position + count)
            position += count
            return count
        }

        override fun close() = Unit
    }

    private fun stream(text: String, chunk: Int): List<String> {
        val hosts = ArrayList<String>()
        BlocklistParser.parse(ChunkReader(text, chunk)) { hosts.add(it) }
        return hosts
    }

    /** The line ranges the old parse() scans, including the range after a final line end. */
    private fun oldLines(text: String): List<String> {
        val lines = ArrayList<String>()
        var lineStart = 0
        while (lineStart <= text.length) {
            var lineEnd = lineStart
            while (lineEnd < text.length && text[lineEnd] != '\n' && text[lineEnd] != '\r') lineEnd++
            lines.add(text.substring(lineStart, lineEnd))
            if (lineEnd >= text.length) break
            lineStart = lineEnd + 1
            if (text[lineEnd] == '\r' && lineStart < text.length && text[lineStart] == '\n') lineStart++
        }
        return lines
    }

    private fun check(label: String, text: String, chunks: IntArray = intArrayOf(1, 2, 3, 7, 8191, 8192, 8193, 100_000)) {
        val expected = VerifyOldHostList.parse(text)
        val perLine = ArrayList<String>()
        for (line in oldLines(text)) perLine.addAll(VerifyOldHostList.parse(line))
        assertEquals("$label: String form", expected, BlocklistParser.parse(text))
        for (chunk in chunks) {
            val streamed = stream(text, chunk)
            assertEquals("$label: set, chunk $chunk", expected, LinkedHashSet(streamed))
            assertEquals("$label: line order, chunk $chunk", perLine, streamed)
        }
    }

    private fun textCases(): List<Pair<String, String>> {
        val label63 = "a".repeat(63)
        val label64 = "a".repeat(64)
        val host253 = listOf(label63, "b".repeat(63), "c".repeat(63), "d".repeat(61)).joinToString(".")
        val host254 = listOf(label63, "b".repeat(63), "c".repeat(63), "d".repeat(62)).joinToString(".")
        return listOf(
            "empty" to "",
            "only lf" to "\n",
            "only cr" to "\r",
            "only crlf" to "\r\n",
            "lf then cr" to "\n\r",
            "mixed ends" to "a.example\r\nb.example\rc.example\nd.example",
            "repeat ends" to "\n\n\r\r\n\r\n",
            "no final end" to "example.com",
            "two lines no end" to "example.com\nexample.org",
            "blank and spaces" to "   \n\t\n \t \n\u000B\u000C\n",
            "comments" to "# comment\nexample.com\n! adblock\nexample.org",
            "inline comments" to "example.com # one\nexample.org\t# two\nthird.net\t#",
            "hash without blank" to "example.com#tail\nexample.org#",
            "hosts file" to
                "0.0.0.0 a.example\n127.0.0.1 b.example\n1.2.3.4 c.example\n0.0.0.0\t\td.example\n" +
                "0.0.0.0\te.example f.example\n0.0.0.0\n127.0.0.1   \n0.0.0.1 g.example",
            "adblock" to
                "||ads.example.com^\n||tracker.example.com^\$third-party\n@@||ok.example.com^\n" +
                "||wild*.example.com^\n||port.example.com:8080^\n||UPPER.Example.COM^",
            "ports and paths" to "example.com:443\nhttps://example.com/x\nwww.example.com/path",
            "ip literals" to "0.0.0.0\n127.0.0.1\n1.2.3.4\n::1\nexample.com\n0.0.0.0 1.2.3.4",
            "numeric last label" to "example.123\n123.example\n0.0.0.0 example.456",
            "uppercase" to "EXAMPLE.COM\n0.0.0.0 MiXeD.Example.Com\nBÜCHER.EXAMPLE",
            "trailing dots" to "example.com.\n0.0.0.0 trailing.example.\n..\nexample.com..",
            "bom" to "\uFEFFexample.com\nexample.org",
            "bom only" to "\uFEFF",
            "non ascii" to "bücher.example\n例え.jp\n0.0.0.0 münchen.de\nΩ.example\nмир.example",
            "label 63/64" to "0.0.0.0 $label63.example\n0.0.0.0 $label64.example\nexample.$label63\nexample.$label64",
            "name 253/254" to "0.0.0.0 $host253\n$host253\n$host254",
            "ascii separators" to "0.0.0.0\u000Bhost.example\n0.0.0.0\u000Chost2.example\n\u000Bexample.net",
            "unicode whitespace" to "\u00A0example.com\n\u2003example.org\n0.0.0.0\u000Bspaced.example",
            "tabs and spaces" to " \t example.com \t \n0.0.0.0\t spaced.example \t\n",
            "inline after hosts" to "0.0.0.0 a.example # comment\n127.0.0.1 b.example\t# tab"
        )
    }

    private fun hugeCases(): List<Pair<String, String>> {
        val spaces = " ".repeat(100_000)
        return listOf(
            "100k spaces then host" to "0.0.0.0$spaces" + "example.com",
            "100k invalid second token" to "0.0.0.0 " + "x".repeat(100_000),
            "100k spaces only tail" to "0.0.0.0 " + spaces,
            "100k comment tail" to "example.com " + spaces + "# comment",
            "100k comment line" to "#" + "x".repeat(100_000),
            "100k token" to "a".repeat(100_000) + ".example",
            "100k trailing spaces after host" to "0.0.0.0" + spaces + "example.com" + spaces,
            "crlf at the buffer boundary" to "example.com\n" + "x".repeat(8179) + "\r\n" + "example.org"
        )
    }

    private fun randomHost(random: Random): String {
        val labels = 1 + random.nextInt(4)
        return (0 until labels).joinToString(".") {
            when (random.nextInt(14)) {
                0 -> "a".repeat(63)
                1 -> "a".repeat(64)
                2 -> "bücher"
                3 -> "例え"
                4 -> "😀"
                else -> buildString {
                    repeat(1 + random.nextInt(10)) { append("abcXYZ019_-".random(random)) }
                }
            }
        }
    }

    private fun fuzzText(seed: Int, lines: Int): String {
        val random = Random(seed)
        val text = StringBuilder()
        repeat(lines) { index ->
            val host = randomHost(random)
            when (random.nextInt(20)) {
                0 -> text.append("# ").append(host)
                1 -> text.append("! ").append(host)
                2 -> text.append("0.0.0.0 ").append(host)
                3 -> text.append("127.0.0.1\t").append(host)
                4 -> text.append(host)
                5 -> text.append("||").append(host).append('^')
                6 -> text.append("||").append(host).append("^\$third-party")
                7 -> text.append("@@||").append(host).append('^')
                8 -> text.append(host).append(" # inline")
                9 -> text.append(host).append("\t# inline")
                10 -> text.append(host).append("#noblank")
                11 -> text.append("||").append(host).append(":8080^")
                12 -> text.append("0.0.0.0 ").append(host).append(". # tail")
                13 -> text.append("   \t")
                14 -> text.append("1.2.3.4 ").append(host)
                15 -> text.append(host.uppercase())
                16 -> text.append("0.0.0.0\t").append(host).append("\u000Bignored")
                17 -> text.append("*.").append(host)
                18 -> text.append("\uFEFF").append(host)
                else -> text.append("0.0.0.0\u000C").append(host)
            }
            when (random.nextInt(5)) {
                0 -> text.append('\n')
                1 -> text.append("\r\n")
                2 -> text.append('\r')
                3 -> if (index != lines - 1) text.append('\n')
                else -> Unit
            }
        }
        return text.toString()
    }

    @Test
    fun fixedCasesMatchTheOldParser() {
        for ((label, text) in textCases()) check(label, text)
    }

    @Test
    fun hugeLinesMatchTheOldParser() {
        for ((label, text) in hugeCases()) check(label, text, intArrayOf(1, 3, 8192, 8193))
    }

    @Test
    fun fuzzMatchesTheOldParserAcrossChunkSizes() {
        for (seed in 1..4) {
            check("fuzz seed $seed", fuzzText(seed, 2000), intArrayOf(1, 2, 3, 8192))
        }
    }
}
