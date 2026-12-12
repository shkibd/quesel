package org.quesel.core.text

import java.util.Random
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Differential test of [MarkdownInline] against the old `Markdown.kt` at 421d694. The TOKEN
 * pattern and the body of the old private inline() are copied below unchanged apart from names
 * (spans dropped, the plain text kept), so this compares against the original behaviour and not
 * against the rewrite.
 */
class VerifyK4MarkdownTest {
    // Old Markdown.kt: private val TOKEN.
    private val TOKEN = Regex("""\*\*(.+?)\*\*|__(.+?)__|`([^`]+)`|(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])|(?<!\w)_(?!\s)(.+?)(?<!\s)_(?!\w)""")

    private data class OldToken(
        val matchStart: Int,
        val matchEnd: Int,
        val start: Int,
        val end: Int,
        val kind: MarkdownInline.Kind,
    )

    /** Old findAll with the old branch order and the group -> span mapping. */
    private fun oldTokens(s: String): List<OldToken> {
        val out = ArrayList<OldToken>()
        for (m in TOKEN.findAll(s)) {
            val g1 = m.groups[1]
            val g2 = m.groups[2]
            val g3 = m.groups[3]
            val g4 = m.groups[4]
            val g5 = m.groups[5]
            val start: Int
            val end: Int
            val kind: MarkdownInline.Kind
            when {
                g1 != null -> {
                    start = g1.range.first
                    end = g1.range.last + 1
                    kind = MarkdownInline.Kind.BOLD
                }
                g2 != null -> {
                    start = g2.range.first
                    end = g2.range.last + 1
                    kind = MarkdownInline.Kind.BOLD
                }
                g3 != null -> {
                    start = g3.range.first
                    end = g3.range.last + 1
                    kind = MarkdownInline.Kind.CODE
                }
                g4 != null -> {
                    start = g4.range.first
                    end = g4.range.last + 1
                    kind = MarkdownInline.Kind.ITALIC
                }
                g5 != null -> {
                    start = g5.range.first
                    end = g5.range.last + 1
                    kind = MarkdownInline.Kind.ITALIC
                }
                else -> error("TOKEN matched without a capture group: ${m.value}")
            }
            out.add(OldToken(m.range.first, m.range.last + 1, start, end, kind))
        }
        return out
    }

    /** Old inline(): text between matches plus each match's content. */
    private fun oldPlain(s: String): String {
        val out = StringBuilder()
        var last = 0
        for (m in TOKEN.findAll(s)) {
            out.append(s, last, m.range.first)
            val text = when {
                m.groups[1] != null -> m.groupValues[1]
                m.groups[2] != null -> m.groupValues[2]
                m.groups[3] != null -> m.groupValues[3]
                m.groups[4] != null -> m.groupValues[4]
                else -> m.groupValues[5]
            }
            out.append(text)
            last = m.range.last + 1
        }
        out.append(s, last, s.length)
        return out.toString()
    }

    /** The new token list rebuilt into the same plain text. */
    private fun newPlain(s: String): String {
        val out = StringBuilder()
        var last = 0
        for (t in MarkdownInline.tokens(s)) {
            out.append(s, last, t.matchStart)
            out.append(s, t.start, t.end)
            last = t.matchEnd
        }
        out.append(s, last, s.length)
        return out.toString()
    }

    private fun check(s: String) {
        val old = oldTokens(s)
        val new = MarkdownInline.tokens(s)
        if (old.size != new.size) {
            fail(
                "token count differs: old=${old.size} ${old.joinToString { "${it.matchStart}..${it.matchEnd}/${it.kind}" }} " +
                    "new=${new.size} ${new.joinToString { "${it.matchStart}..${it.matchEnd}/${it.kind}" }} input=${esc(s)}",
            )
        }
        for (i in old.indices) {
            val o = old[i]
            val n = new[i]
            if (o.matchStart != n.matchStart || o.matchEnd != n.matchEnd ||
                o.start != n.start || o.end != n.end || o.kind != n.kind
            ) {
                fail(
                    "token $i differs: old=${o.matchStart}..${o.matchEnd} content=${o.start}..${o.end}/${o.kind} " +
                        "new=${n.matchStart}..${n.matchEnd} content=${n.start}..${n.end}/${n.kind} input=${esc(s)}",
                )
            }
        }
        val op = oldPlain(s)
        val np = newPlain(s)
        if (op != np) fail("plain text differs: old=${esc(op)} new=${esc(np)} input=${esc(s)}")
    }

    @Test
    fun handPickedMarkers() {
        val cases = listOf(
            // The brief's cases.
            "***a***", "**a*b**", "_a_b_", "a_b_c", "*a *", "* a*",
            "*a **b**", "`a\nb`",
            // Nested and adjacent markers, both weights.
            "**a *b* c**", "**a _b_ c**", "*a **b** c*", "_a __b__ c_",
            "**a**b**c**", "**a** **b**", "*a**b*", "*a**b**c*", "**__a__**", "__*a*__",
            "***", "****", "*****", "___", "____",
            // Unclosed markers followed by closed ones.
            "**a *b*", "*a _b_", "_a *b*", "`a **b**", "**a `b`", "__a _b_",
            // Markers at the string ends and lone markers.
            "**", "*", "_", "__", "`", "`a", "a`", "**a", "a**", "*a", "a*", "_a", "a_",
            "\n**a**\n", "**a**\r\n", "\r**a**", "\t*a*\t",
            // Line terminators: dot does not match them, [^`] does.
            "**a\nb**", "*a\nb*", "__a\nb__", "_a\nb_", "**a\rb**", "*a\rb*",
            "**a\u0085b**", "*a\u0085b*", "**a\u2028b**", "*a\u2028b*", "**a\u2029b**", "*a\u2029b*",
            "`a\nb`", "`a\rb`", "`a\u0085b`", "`a\u2028b`", "`a\u2029b`", "`a\r\nb`", "`a\n\nb`",
            // Whitespace rules around the italic markers.
            "*a\tb*", "_\ta_", "**\ta**", "**a\t**", "*a\nb *", "* a*", "*\ta*", "*a *",
            "a * b * c", "a _ b _ c", "(*a*)", "(_a_)", "(_a_)!", "a ** b ** c",
            // Code versus bold/italic precedence (leftmost alternative wins).
            "`**a**`", "``a``", "```a```", "`a``b`", "`*a*`", "`_a_`", "**`a`**", "*`a`*",
            // Underscore word-boundary rules (ASCII \w only).
            "a_b_c", "a__b__c", "1_a_", "a_1_", "_1_", "a_b_", "_a_b",
            // Non-ASCII is not \w for the lookarounds.
            "é*a*", "é_a_", "*é*", "_é_", "aé_b_", "é_a_b", "😀*a*", "*😀*", "**😀**", "😀_a_",
            // UTF-16 code units: lone surrogates and NUL are ordinary characters for the regex.
            "\u0000", "**\u0000**", "`\u0000`", "*\u0000*", "\uD83D", "\uDE00",
            "**\uD83D**", "*\uDE00*", "`\uD83D\uDE00`", "\uD83D*a*\uDE00", "\u0000*\u0000*\u0000",
            // Empty and whitespace-only strings.
            "", " ", "\t", "\n", "\r", "\u0085", "\u2028", " \t\n\r ",
            // Long-ish runs of markers.
            "****a****", "*****a*****", "_____a_____", "**a****b**", "*a***b*",
            "**a**__b__`c`*d*_e_",
        )
        for (s in cases) check(s)
    }

    @Test
    fun randomShortStrings() {
        randomPass(seed = 0x4B34_4D44_3031L, maxLen = 8, count = 50_000)
    }

    @Test
    fun randomMediumStrings() {
        randomPass(seed = 0x4B34_4D44_3032L, maxLen = 32, count = 50_000)
    }

    @Test
    fun randomLongerStrings() {
        randomPass(seed = 0x4B34_4D44_3033L, maxLen = 80, count = 50_000)
    }

    @Test
    fun randomFullLengthStrings() {
        randomPass(seed = 0x4B34_4D44_3034L, maxLen = 200, count = 50_000)
    }

    @Test
    fun randomMarkerHeavyStrings() {
        // Same alphabet as the other passes, but markers are picked more often than by chance.
        randomPass(seed = 0x4B34_4D44_3035L, maxLen = 64, count = 20_000, alphabet = "*_`**__``  ab")
    }

    @Test
    fun longLinesWithManyUnclosedMarkersFinishFast() {
        val cases = listOf(
            "*a".repeat(2500),
            "_a".repeat(2500),
            "`a".repeat(2500),
            "a*".repeat(2500),
            "*a ".repeat(1250),
            "**a".repeat(1250),
            "__a".repeat(1250),
            "*".repeat(5000),
            "_".repeat(5000),
            "`".repeat(5000),
            "`" + "a\n".repeat(2499) + "`", // one code span across 2499 line breaks
        )
        for (s in cases) {
            check(s)
            MarkdownInline.tokens(s) // warm up before the timed call
            val t0 = System.nanoTime()
            val tokens = MarkdownInline.tokens(s)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("5000-char input took ${ms}ms, tokens=${tokens.size}: ${esc(s.take(40))}...", ms < 2000)
        }
    }

    private fun randomPass(seed: Long, maxLen: Int, count: Int, alphabet: String = ALPHABET) {
        val rnd = Random(seed)
        var smallest: String? = null
        var problem: String? = null
        repeat(count) {
            val len = rnd.nextInt(maxLen + 1)
            val sb = StringBuilder(len)
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.length)]) }
            val s = sb.toString()
            try {
                check(s)
            } catch (e: AssertionError) {
                val cur = smallest
                if (cur == null || s.length < cur.length) {
                    smallest = s
                    problem = e.message
                }
            } catch (e: RuntimeException) {
                val cur = smallest
                if (cur == null || s.length < cur.length) {
                    smallest = s
                    problem = "${e.javaClass.name}: ${e.message}"
                }
            }
        }
        val bad = smallest
        if (bad != null) fail("seed=$seed maxLen=$maxLen ${problem.orEmpty()} input=${esc(bad)}")
    }

    /** Escaped and capped so a 5000-char failure message stays readable. */
    private fun esc(s: String): String {
        val b = StringBuilder()
        var cut = false
        for (c in s) {
            if (b.length >= 400) {
                cut = true
                break
            }
            when (c) {
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                else -> if (c.code in 0x20..0x7E) b.append(c) else {
                    b.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                }
            }
        }
        if (cut) b.append("...(").append(s.length).append(" chars)")
        return b.toString()
    }

    private companion object {
        // Alphabet from the brief: markers, letters, space, tab, line terminators (\u2028 is the
        // U+2028 line separator in the brief's list), é, digit, dot.
        const val ALPHABET: String = "*_`ab \t\n\r\u0085\u2028é1."
    }
}
