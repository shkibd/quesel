package org.quesel.core.json

import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 4.10.5: accumulating small integers in a Long must return the same Long/Double as the old
 * substring + toLongOrNull()/toDouble() path, for every number shape. [OldMiniJson421] is the
 * parser copied from 421d694.
 */
class MiniJsonNumberEquivalenceTest {
    private fun parseOld(text: String): Any? = OldMiniJson421.parse(text)

    private fun compareDocument(label: String, text: String) {
        val old = try {
            parseOld(text)
        } catch (e: IllegalArgumentException) {
            e
        }
        val now = try {
            MiniJson.parse(text)
        } catch (e: IllegalArgumentException) {
            e
        }
        if (old is IllegalArgumentException) {
            assertTrue("$label: new parser accepted a document the old one rejected", now is IllegalArgumentException)
            assertEquals("$label: error text", old.message, (now as IllegalArgumentException).message)
        } else {
            assertTrue("$label: new parser rejected a valid document", now !is IllegalArgumentException)
            assertEquals("$label: parsed value", old, now)
        }
    }

    @Test
    fun everyNumberBoundaryParsesLikeTheOldCode() {
        val tokens = listOf(
            "0", "-0", "1", "-1", "42", "-42", "007", "-007", "01", "-",
            "9223372036854775807", "9223372036854775806", "-9223372036854775807", "-9223372036854775808",
            "9223372036854775808", "-9223372036854775809", "9223372036854775809", "-9223372036854775810",
            "18446744073709551615", "18446744073709551616", "99999999999999999999999999999999999999",
            "-99999999999999999999999999999999999999",
            "1.5", "-1.5", "0.0", "-0.0", "1.", ".5", "1e3", "1E+3", "1e-3", "1E-0", "1e", "1e+", "1e-",
            "1.0e3", "-1.0E-3", "1e308", "-1e308", "1e309", "-1e309", "4.9e-324", "1e-324", "2.2250738585072014E-308",
            "123456789012345678901234567890.12345", "1.7976931348623157e308", "1.7976931348623159e308",
            "9007199254740993", "4503599627370497.0", "-4503599627370497.0",
        )
        for (token in tokens) compareDocument("number '$token'", """{"n": $token}""")
        // A bare number at the document root takes the same path.
        for (token in tokens) compareDocument("root '$token'", token)
    }

    @Test
    fun randomDocumentsMatchTheOldParser() {
        val random = Random(20261211)
        fun number(): String = when (random.nextInt(6)) {
            0 -> random.nextInt().toString()
            1 -> random.nextLong().toString()
            2 -> "0"
            3 -> "${random.nextInt(1000)}.${random.nextInt(1000)}"
            4 -> "${random.nextInt(100)}e${random.nextInt(20) - 10}"
            else -> "-${random.nextLong()}"
        }
        fun value(depth: Int): String = when (if (depth > 0) random.nextInt(8) else random.nextInt(5)) {
            0 -> number()
            1 -> "\"${random.nextInt(1000)}\""
            2 -> "true"
            3 -> "false"
            4 -> "null"
            5 -> "[" + (0 until random.nextInt(5)).joinToString(",") { value(depth - 1) } + "]"
            6 -> "{" + (0 until random.nextInt(4)).joinToString(",") {
                "\"k$it\":" + value(depth - 1)
            } + "}"
            else -> number()
        }
        repeat(500) { round -> compareDocument("round $round", value(3)) }
    }

    @Test
    fun realModelFilesParseExactlyLikeTheOldParser() {
        val dir = File(System.getProperty("quesel.fixtures") ?: "core/fixtures", "mt-de-en")
        val files = listOf("vocab.json", "config.json", "generation_config.json", "reference.json", "tokenizer_config.json")
        val present = files.map { File(dir, it) }.filter { it.isFile }
        assumeTrue("MT fixture files are missing in $dir", present.isNotEmpty())
        for (file in present) compareDocument(file.name, file.readText())
    }

    @Test
    fun vocabParseTimingIsPrinted() {
        val dir = File(System.getProperty("quesel.fixtures") ?: "core/fixtures", "mt-de-en")
        val file = File(dir, "vocab.json")
        assumeTrue("vocab.json fixture is missing", file.isFile)
        val text = file.readText()
        repeat(2) {
            OldMiniJson421.parse(text)
            MiniJson.parse(text)
        }
        fun time(parse: (String) -> Any?): Long {
            var best = Long.MAX_VALUE
            repeat(5) {
                val start = System.nanoTime()
                repeat(20) { parse(text) }
                best = minOf(best, System.nanoTime() - start)
            }
            return best / 20
        }
        val oldNanos = time { OldMiniJson421.parse(it) }
        val newNanos = time { MiniJson.parse(it) }
        println("MiniJson vocab.json: old=${oldNanos / 1_000_000.0} ms new=${newNanos / 1_000_000.0} ms (not asserted)")
        assertEquals(OldMiniJson421.parse(text), MiniJson.parse(text))
    }
}
