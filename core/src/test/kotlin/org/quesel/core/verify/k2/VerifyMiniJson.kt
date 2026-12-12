package org.quesel.core.verify.k2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.json.MiniJson
import java.util.Random

/**
 * The JSON parser at 421d694 against the rewritten one: values (Long vs Double included) and
 * errors must be identical for the hand-picked corpus, random documents and the real fixtures.
 */
class VerifyMiniJsonDifferentialTest {
    private fun label(text: String): String {
        val escaped = text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")
            .replace("\t", "\\t").take(160)
        return "parse(\"$escaped\") len=${text.length}"
    }

    private fun assertSameParse(text: String) {
        val before = V2Support.outcome { V2OldMiniJson.parse(text) }
        val after = V2Support.outcome { MiniJson.parse(text) }
        V2Support.assertSameOutcome(before, after, label(text))
        val oldValue = (before as? V2Support.Outcome.Value)?.value
        val newValue = (after as? V2Support.Outcome.Value)?.value
        if (before is V2Support.Outcome.Value) assertJsonSame(oldValue, newValue, label(text))
    }

    private fun assertJsonSame(expected: Any?, actual: Any?, path: String) {
        when (expected) {
            null -> assertNull("$path: expected null", actual)
            is Map<*, *> -> {
                assertTrue("$path: expected a map, got ${actual?.javaClass}", actual is Map<*, *>)
                val map = actual as Map<*, *>
                assertEquals("$path: keys", expected.keys, map.keys)
                assertEquals("$path: key iteration order", expected.keys.toList(), map.keys.toList())
                for (key in expected.keys) assertJsonSame(expected[key], map[key], "$path.$key")
            }
            is List<*> -> {
                assertTrue("$path: expected a list, got ${actual?.javaClass}", actual is List<*>)
                val list = actual as List<*>
                assertEquals("$path: list size", expected.size, list.size)
                for (i in expected.indices) assertJsonSame(expected[i], list[i], "$path[$i]")
            }
            is String -> {
                assertTrue("$path: expected a String, got ${actual?.javaClass}", actual is String)
                assertEquals("$path: string", expected, actual)
            }
            is Long -> {
                assertTrue("$path: expected a Long, got ${actual?.javaClass}", actual is Long)
                assertEquals("$path: long", expected, actual)
            }
            is Double -> {
                assertTrue("$path: expected a Double, got ${actual?.javaClass}", actual is Double)
                V2Support.assertDoubleBits(expected, actual as Double, "$path: double")
            }
            is Boolean -> {
                assertTrue("$path: expected a Boolean, got ${actual?.javaClass}", actual is Boolean)
                assertEquals("$path: boolean", expected, actual)
            }
            else -> throw AssertionError("$path: unexpected parsed type ${expected.javaClass}")
        }
    }

    @Test
    fun numberCorpusMatchesOld() {
        val numbers = listOf(
            "0", "-0", "0.0", "-0.0", "1", "-1", "1e400", "-1e400", "-1E-400", "1e-400",
            "0.1", "0.30000000000000004", "123456789012345678901", "9223372036854775807",
            "-9223372036854775808", "9223372036854775808", "-9223372036854775809",
            "1.7976931348623157e308", "1.7976931348623159e308", "4.9e-324", "1e-324",
            "01", "00", "-01", "+1", ".5", "1.", "-", "1e", "1e+", "1e-", "--1", "1..2",
            "1e1e1", "0x10", "Infinity", "NaN", "1,2", "1 2", "\u22121", "\u0661",
            "1.0e", "1e+00000000000000000002", "1E+02", "1E-02", "-1.5E+3",
            "1" + "0".repeat(308), "9".repeat(400), "-" + "9".repeat(400),
            "0." + "9".repeat(400), "1e" + "0".repeat(400) + "1", "1e-" + "0".repeat(400) + "1",
            "1." + "0".repeat(400), "-0." + "0".repeat(400),
        )
        for (text in numbers) {
            assertSameParse(text)
            assertSameParse("[ $text ]")
            assertSameParse("{\"n\": $text}")
        }
    }

    @Test
    fun documentCorpusMatchesOld() {
        val documents = listOf(
            "", " ", "\t\r\n", "\uFEFF", "\uFEFF null", "\uFEFF\uFEFFnull",
            "{}", "[]", "null", "true", "false", "tru", "truex", "nul", "nulll", "false0",
            "\"\"", "\"a\"", "\"\\u0000\"", "\"\\u00e9\"", "\"\\ud83d\\ude00\"", "\"\\ud800\"",
            "\"\\udc00\"", "\"\\ud83d\"", "\"\\uZZZZ\"", "\"\\u12\"", "\"\\q\"", "\"\\\"\"",
            "\"\\\\\"", "\"\\/\"", "\"\\b\\f\\n\\r\\t\"", "\"a\nb\"", "\"a\u0001b\"",
            "\"unterminated", "{\"a\":1}", "{\"a\":1,}", "{\"a\":1 \"b\":2}", "{a:1}",
            "{\"a\" 1}", "{\"a\":}", "{\"a\":1,\"a\":2}", "{\"\":1}", "{\"a\":{}}",
            "[1]", "[1,]", "[1 2]", "[,1]", "[1,,2]", "[[[[[[[[[[0]]]]]]]]]]",
            "true false", "1 2", "null null", "[true,false,null,0,-0,0.0,-0.0,1e2,\"s\"]",
            "{\"\\ud83d\\ude00\":\"\\ud83d\\ude00\"}",
            "{\"a\":1,\"b\":[2,3,{\"c\":null}]}",
            "[" + "[" .repeat(63) + "0" + "]".repeat(64),
            "[" + "[" .repeat(64) + "0" + "]".repeat(65),
            "[".repeat(200), "{\"a\":".repeat(100), "]".repeat(3),
        )
        for (document in documents) assertSameParse(document)
    }

    private fun quoted(random: Random): String {
        val sb = StringBuilder("\"")
        repeat(random.nextInt(8)) {
            when (random.nextInt(8)) {
                0 -> sb.append('a' + random.nextInt(26))
                1 -> sb.append("\\n")
                2 -> sb.append("\\\"")
                3 -> sb.append("\\\\")
                4 -> sb.append("\\u00e9")
                5 -> sb.append("\\ud83d\\ude00")
                6 -> sb.append("\u00e9")
                else -> sb.append("\\u0000")
            }
        }
        return sb.append('"').toString()
    }

    private val numberPool = listOf(
        "0", "-0", "1", "-7", "12", "12345678901234567890", "9223372036854775807",
        "-9223372036854775808", "0.1", "-0.0", "1e0", "1E+3", "-2.5e-2", "1e400", "1e-400",
    )

    private fun value(random: Random, depth: Int): String {
        if (depth <= 0) {
            return when (random.nextInt(5)) {
                0 -> numberPool[random.nextInt(numberPool.size)]
                1 -> quoted(random)
                2 -> "true"
                3 -> "false"
                else -> "null"
            }
        }
        return when (random.nextInt(5)) {
            0 -> numberPool[random.nextInt(numberPool.size)]
            1 -> quoted(random)
            2 -> {
                val sb = StringBuilder("[")
                val count = random.nextInt(5)
                for (i in 0 until count) {
                    if (i > 0) sb.append(',')
                    sb.append(value(random, depth - 1))
                }
                sb.append(']').toString()
            }
            3 -> {
                val sb = StringBuilder("{")
                val count = random.nextInt(4)
                for (i in 0 until count) {
                    if (i > 0) sb.append(',')
                    sb.append(quoted(random)).append(':').append(value(random, depth - 1))
                }
                sb.append('}').toString()
            }
            else -> {
                val pad = " \t\n\r".repeat(random.nextInt(2))
                "$pad${value(random, 0)}$pad"
            }
        }
    }

    private fun mutate(random: Random, text: String): String {
        if (text.isEmpty()) return text
        val at = random.nextInt(text.length + 1)
        val pool = "{}[],:\"\\ 0123456789tfn.-+eE\u0001"
        return when (random.nextInt(4)) {
            0 -> text.substring(0, at) + pool[random.nextInt(pool.length)] + text.substring(at)
            1 -> text.removeRange(at.coerceAtMost(text.length - 1), (at.coerceAtMost(text.length - 1) + 1).coerceAtMost(text.length))
            2 -> if (at < text.length) text.substring(0, at) + pool[random.nextInt(pool.length)] + text.substring(at + 1) else text
            else -> text.substring(0, at)
        }
    }

    @Test
    fun seededRandomDocumentsMatchOld() {
        val random = Random(2026121201L)
        repeat(5000) { index ->
            assertSameParse(value(random, 1 + random.nextInt(4)))
        }
        repeat(5000) { index ->
            var text = value(random, 1 + random.nextInt(4))
            repeat(1 + random.nextInt(3)) { text = mutate(random, text) }
            assertSameParse(text)
        }
    }

    @Test
    fun fixtureDocumentsMatchOld() {
        val files = listOf(
            "mt-de-en/vocab.json",
            "mt-de-en/config.json",
            "mt-de-en/generation_config.json",
            "mt-de-en/tokenizer_config.json",
            "ocr/images/manifest.json",
        )
        for (relative in files) {
            V2Support.assumeFixtures(relative)
            val text = V2Support.fixture(relative).readText()
            assertSameParse(text)
        }
    }
}
