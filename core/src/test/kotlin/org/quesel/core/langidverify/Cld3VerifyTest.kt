package org.quesel.core.langidverify

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.quesel.core.langid.Cld3
import org.quesel.core.langid.Cld3Model
import org.quesel.core.langid.Guess
import java.io.File
import kotlin.math.abs

/**
 * Differential check of the Kotlin CLD3 port against the official gcld3 3.0.13 binding.
 *
 * The fixture uses gcld3 with `NNetLanguageIdentifier(0, 700)`
 * and holds self-authored texts. The test compares:
 *  - `FindLanguage` with `Cld3.rank`;
 *  - `FindTopNMostFreqLangs(text, 3)` with `Cld3.identify`;
 * and prints one tab-separated line per difference before failing.
 */
class Cld3VerifyTest {
    private companion object {
        // Georgian Mtavruli, Cherokee upper/lower-case, Cyrillic Extended-C, Latin
        // Extended-E, Arabic additions, Devanagari Extended-A, Myanmar Extended-B and
        // Combining Diacritical Marks Extended: all assigned after Unicode 6.2.
        val POST_UNICODE_62_RANGES = listOf(
            0x08B6..0x08BE,
            0x13A0..0x13F5,
            0x1AB0..0x1ABE,
            0x1C80..0x1C8F,
            0x1C90..0x1CBF,
            0xA8FE..0xA8FF,
            0xA9E0..0xA9EF,
            0xAB30..0xAB6F,
            0xAB70..0xABBF,
        )

        // The two Unicode versions classify these cases differently.
        val ALLOWED_UNICODE_62_DEVIATIONS = setOf(
            "t0386", "t0387", "t0388", "t0392", "t0393", "t0394", "t0601",
            "t0724", "t0725", "t0726", "t0727", "t0728", "t0729", "t0730",
            "t0731", "t0732", "t0733", "t0734", "t0735", "t0736", "t0737",
            "t0738", "t0741", "t0743", "t0744", "t0745", "t0746", "t0747",
            "t0748", "t0749", "t1172",
        )
    }

    @Test
    fun matchesOfficialBinding() {
        val assetPath = System.getProperty("quesel.langidAsset")
        assertNotNull("quesel.langidAsset is not set", assetPath)
        val asset = File(requireNotNull(assetPath))
        assertTrue("CLD3 asset missing: $asset", asset.isFile)
        val model = asset.inputStream().use { Cld3Model.read(it) }
        val cld3 = Cld3(model)

        val stream = Cld3VerifyTest::class.java.getResourceAsStream("/langid-verify/cld3-verify.jsonl")
        assertNotNull("fixture /langid-verify/cld3-verify.jsonl is missing", stream)
        val cases = requireNotNull(stream).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotBlank() }.map { parseCase(it) }.toList()
        }
        assertTrue("fixture has no cases", cases.isNotEmpty())
        val missingAllowed = ALLOWED_UNICODE_62_DEVIATIONS - cases.map { it.id }.toSet()
        assertTrue("allowed ids missing from the fixture: $missingAllowed", missingAllowed.isEmpty())

        val differences = ArrayList<String>()
        val differingCases = ArrayList<String>()
        val matched = intArrayOf(0, 0)
        var allowedDifferences = 0
        for (case in cases) {
            val caseDifferences = ArrayList<String>()
            var bad = 0
            if (case.error != null) {
                caseDifferences.add(diff(case, "binding", "error", case.error, "accepted", ""))
                bad++
            } else {
                val rank = try {
                    cld3.rank(case.text, 3)
                } catch (e: Exception) {
                    caseDifferences.add(diff(case, "rank", "throws", e.javaClass.simpleName, "answer", ""))
                    bad++
                    null
                }
                val top = try {
                    cld3.identify(case.text, 3)
                } catch (e: Exception) {
                    caseDifferences.add(diff(case, "identify", "throws", e.javaClass.simpleName, "answer", ""))
                    bad++
                    null
                }

                if (rank != null && top != null) {
                    case.find?.let { expected ->
                        val got = rank.firstOrNull()
                        if (got == null) {
                            val shown = "${expected.language}/${expected.probability}/${expected.reliable}"
                            caseDifferences.add(diff(case, "rank", "top", shown, "empty", ""))
                            bad++
                        } else {
                            bad += compare(case, "rank", "language", expected.language, got.language, caseDifferences)
                            bad += compareProbability(case, "rank", "probability", expected.probability, got.probability, caseDifferences)
                            bad += compare(case, "rank", "reliable", expected.reliable, got.reliable, caseDifferences)
                        }
                    }

                    if (top.size != case.top.size) {
                        caseDifferences.add(diff(case, "identify", "count", case.top.size, top.size, ""))
                        bad++
                    }
                    for (index in 0 until minOf(top.size, case.top.size)) {
                        val expected = case.top[index]
                        val got = top[index]
                        val where = "top[$index]"
                        bad += compare(case, "identify", "$where.language", expected.language, got.language, caseDifferences)
                        bad += compareProbability(case, "identify", "$where.probability", expected.probability, got.probability, caseDifferences)
                        bad += compare(case, "identify", "$where.reliable", expected.reliable, got.reliable, caseDifferences)
                    }

                    if (bad > 0 && case.id !in ALLOWED_UNICODE_62_DEVIATIONS) {
                        val shownRank = rank.firstOrNull()?.let(::showGuess) ?: "empty"
                        val shownTop = top.joinToString(",", "[", "]") { showGuess(it) }
                        val expectedRank = case.find?.let(::showGuess) ?: "none"
                        val expectedTop = case.top.joinToString(",", "[", "]") { showGuess(it) }
                        differingCases.add(
                            "CASE\t${case.id}\t${case.category}\tbinding.rank=$expectedRank" +
                                "\tbinding.top=$expectedTop\tport.rank=$shownRank\tport.top=$shownTop" +
                                "\ttext=${escape(case.text)}",
                        )
                    }
                }
            }

            if (case.id in ALLOWED_UNICODE_62_DEVIATIONS) {
                if (!hasPostUnicode62Codepoint(case.text)) {
                    fail("allowed id ${case.id} has no code point newer than Unicode 6.2: ${escape(case.text)}")
                }
                if (caseDifferences.isNotEmpty()) {
                    allowedDifferences++
                    println("ALLOWED\t${case.id}\t${case.category}\ttext=${escape(case.text)}")
                }
                matched[0]++
            } else if (caseDifferences.isNotEmpty()) {
                differences.addAll(caseDifferences)
                matched[1]++
            } else {
                matched[0]++
            }
        }

        println("CLD3VERIFY cases=${cases.size} matched=${matched[0]} differing=${matched[1]} " +
            "allowedDeviationCases=$allowedDifferences")
        println("DIFF\tcase\tapi\tfield\tbinding\tport\ttext")
        differingCases.forEach(::println)
        differences.forEach(::println)
        if (differences.isNotEmpty()) {
            fail(
                "${differingCases.size} cases differ between the port and gcld3 3.0.13 " +
                    "(${differences.size} field differences); all are printed above",
            )
        }
    }

    /**
     * CLD2's generated Unicode tables are frozen at Unicode 6.2 while the JVM knows later
     * assignments, so these texts are expected to differ.  Every id in this set must contain a
     * code point from [POST_UNICODE_62_RANGES]; the check above prevents the list from hiding a
     * real bug in older characters.
     */
    private fun hasPostUnicode62Codepoint(text: String): Boolean {
        var at = 0
        while (at < text.length) {
            val codepoint = text.codePointAt(at)
            if (POST_UNICODE_62_RANGES.any { codepoint in it }) return true
            at += Character.charCount(codepoint)
        }
        return false
    }

    private fun showGuess(guess: Guess): String =
        "${guess.language}/${guess.probability}/${guess.reliable}"

    private fun showGuess(guess: Expected): String =
        "${guess.language}/${guess.probability}/${guess.reliable}"

    private fun compare(
        case: Case,
        api: String,
        field: String,
        expected: Any,
        got: Any,
        out: MutableList<String>,
    ): Int {
        if (expected != got) {
            out.add(diff(case, api, field, expected, got, ""))
            return 1
        }
        return 0
    }

    private fun compareProbability(
        case: Case,
        api: String,
        field: String,
        expected: Double,
        got: Float,
        out: MutableList<String>,
    ): Int {
        if (abs(expected - got.toDouble()) > 1e-4) {
            out.add(diff(case, api, field, expected, got, ""))
            return 1
        }
        return 0
    }

    private fun diff(case: Case, api: String, field: String, expected: Any, got: Any, note: String): String =
        "DIFF\t${case.id}\t$api\t$field\t$expected\t$got\ttext=${escape(case.text)}$note"

    private fun escape(text: String): String = buildString(text.length + 8) {
        append('"')
        for (ch in text) {
            when {
                ch == '\\' -> append("\\\\")
                ch == '"' -> append("\\\"")
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch.code in 0x20..0x7E -> append(ch)
                else -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            }
        }
        append('"')
    }

    private data class Expected(val language: String, val probability: Double, val reliable: Boolean)

    private data class Case(
        val id: String,
        val category: String,
        val text: String,
        val find: Expected?,
        val top: List<Expected>,
        val error: String?,
    )

    private fun parseCase(line: String): Case {
        val root = Parser(line).parse() as Map<*, *>
        val top = (root["top"] as List<*>).map { guess(it as Map<*, *>) }
        val find = (root["find"] as Map<*, *>?)?.let { guess(it) }
        return Case(
            id = root["id"] as String,
            category = root["cat"] as String,
            text = root["text"] as String,
            find = find,
            top = top,
            error = root["error"] as String?,
        )
    }

    private fun guess(map: Map<*, *>): Expected = Expected(
        language = map["l"] as String,
        probability = map["p"] as Double,
        reliable = map["r"] as Boolean,
    )

    /** Minimal JSON reader; the fixture is a flat JSON object per line that json.dumps wrote. */
    private class Parser(private val data: String) {
        private var at = 0

        fun parse(): Any? {
            val value = value()
            whitespace()
            require(at == data.length) { "trailing JSON at $at" }
            return value
        }

        private fun whitespace() {
            while (at < data.length && data[at].isWhitespace()) at++
        }

        private fun value(): Any? {
            whitespace()
            require(at < data.length) { "truncated JSON" }
            return when (data[at]) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        private fun obj(): Map<String, Any?> {
            at++
            val result = LinkedHashMap<String, Any?>()
            whitespace()
            if (data[at] == '}') {
                at++
                return result
            }
            while (true) {
                whitespace()
                val key = string()
                whitespace()
                require(data[at++] == ':') { "':' expected at $at" }
                result[key] = value()
                whitespace()
                if (data[at] == ',') {
                    at++
                } else {
                    require(data[at++] == '}') { "'}' expected at $at" }
                    return result
                }
            }
        }

        private fun array(): List<Any?> {
            at++
            val result = ArrayList<Any?>()
            whitespace()
            if (data[at] == ']') {
                at++
                return result
            }
            while (true) {
                result.add(value())
                whitespace()
                if (data[at] == ',') {
                    at++
                } else {
                    require(data[at++] == ']') { "']' expected at $at" }
                    return result
                }
            }
        }

        private fun string(): String {
            require(data[at++] == '"') { "string expected at $at" }
            val result = StringBuilder()
            while (true) {
                val ch = data[at++]
                when {
                    ch == '"' -> return result.toString()
                    ch == '\\' -> when (val escape = data[at++]) {
                        '"' -> result.append('"')
                        '\\' -> result.append('\\')
                        '/' -> result.append('/')
                        'b' -> result.append('\b')
                        'f' -> result.append('\u000C')
                        'n' -> result.append('\n')
                        'r' -> result.append('\r')
                        't' -> result.append('\t')
                        'u' -> {
                            result.append(data.substring(at, at + 4).toInt(16).toChar())
                            at += 4
                        }
                        else -> throw IllegalArgumentException("bad escape \\$escape")
                    }
                    else -> result.append(ch)
                }
            }
        }

        private fun number(): Double {
            val start = at
            while (at < data.length && (data[at].isDigit() || data[at] in "+-.eE")) at++
            return data.substring(start, at).toDouble()
        }

        private fun <T> literal(text: String, value: T): T {
            require(data.startsWith(text, at)) { "$text expected at $at" }
            at += text.length
            return value
        }
    }
}
