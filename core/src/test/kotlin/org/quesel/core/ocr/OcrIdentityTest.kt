package org.quesel.core.ocr

import java.io.File
import kotlin.math.abs
import kotlin.math.max
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Golden dump of the OCR output for every fixture image: detected lines, merged lines and
 * paragraph blocks. Any change in text, line count, reading order, boxes or confidence fails with
 * the first differing line. Text and structure must match byte for byte; numbers to a relative
 * [TOLERANCE], because the same float math rounds differently in the last digit on another CPU
 * (GitHub's runners give a confidence of 0.99741834 where this machine gives 0.9974184). The
 * fixture run is fixture-gated; the expected output lives in `src/test/resources/ocr/identity.txt`.
 */
class OcrIdentityTest {
    @Test
    fun matchesTheStoredGoldenDump() {
        assumeTrue("OCR fixtures are missing (run tools/fetch_test_models.sh)", Models.available)
        val golden = readGolden()
        val dir = Fixtures.file("ocr/images")
        val needed = Regex("(?m)^== (\\S+) maxSide=\\d+ lines=")
            .findAll(golden)
            .map { it.groupValues[1] }
            .toSet()
        assumeTrue("no fixture images in $dir", needed.isNotEmpty())
        assumeTrue(
            "fixture images are missing: ${needed.filterNot { File(dir, it).isFile }}",
            needed.all { File(dir, it).isFile },
        )

        val actual = StringBuilder()
        for (image in needed.sorted()) {
            val pixels = Fixtures.loadImage("ocr/images/$image")
            for (maxSide in listOf(960, 1600)) {
                val lines = Models.run(pixels, maxSide)
                actual.append("== $image maxSide=$maxSide lines=${lines.size}\n")
                dumpLines(actual, "line", lines)
                dumpLines(actual, "merged", LineMerge.merge(lines))
                val blocks = TextLayout.groupBlocks(lines)
                actual.append("== $image maxSide=$maxSide blocks=${blocks.size}\n")
                blocks.forEachIndexed { i, block ->
                    actual.append("block $i lines=${block.lines.size}\n")
                    dumpLines(actual, "  block-line", block.lines)
                }
            }
        }
        assertSameDump(golden, actual.toString())
    }

    private fun readGolden(): String {
        val stream = javaClass.getResourceAsStream("/ocr/identity.txt")
        assumeTrue("the golden dump is not on the test classpath", stream != null)
        return checkNotNull(stream).bufferedReader().use { it.readText() }
    }

    private fun dumpLines(out: StringBuilder, prefix: String, lines: List<TextLine>) {
        lines.forEachIndexed { i, line ->
            val xs = line.quad.xs.joinToString(",") { it.toString() }
            val ys = line.quad.ys.joinToString(",") { it.toString() }
            val pos = line.charPos.joinToString(",") { it.toString() }
            out.append("$prefix $i conf=${line.confidence} xs=[$xs] ys=[$ys] pos=[$pos] text=${escape(line.text)}\n")
        }
    }

    private fun assertSameDump(expected: String, actual: String) {
        if (expected == actual) return
        val expectedLines = expected.split('\n')
        val actualLines = actual.split('\n')
        var line = 0
        while (line < expectedLines.size && line < actualLines.size && sameLine(expectedLines[line], actualLines[line])) line++
        if (line == expectedLines.size && line == actualLines.size) return
        val want = expectedLines.getOrNull(line) ?: "<end of golden>"
        val got = actualLines.getOrNull(line) ?: "<end of output>"
        fail("OCR output differs at line ${line + 1}:\n  golden: $want\n  actual: $got")
    }

    /** Same text and structure, and every decimal number within [TOLERANCE] of the golden one. */
    private fun sameLine(want: String, got: String): Boolean {
        if (want == got) return true
        // The recognised text comes last and is compared as it is: digits in it are text.
        val (wantHead, wantText) = splitText(want)
        val (gotHead, gotText) = splitText(got)
        if (wantText != gotText) return false
        if (DECIMAL.replace(wantHead, "#") != DECIMAL.replace(gotHead, "#")) return false
        val a = DECIMAL.findAll(wantHead).map { it.value.toDouble() }.toList()
        val b = DECIMAL.findAll(gotHead).map { it.value.toDouble() }.toList()
        return a.size == b.size && a.zip(b).all { (x, y) -> abs(x - y) <= TOLERANCE * max(1.0, abs(x)) }
    }

    private fun splitText(line: String): Pair<String, String> {
        val at = line.indexOf(" text=")
        return if (at < 0) line to "" else line.substring(0, at) to line.substring(at)
    }

    private fun escape(text: String): String = buildString {
        for (c in text) when (c) {
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
    }

    private companion object {
        const val TOLERANCE = 1e-4
        val DECIMAL = Regex("""-?\d+\.\d+(?:E-?\d+)?""")
    }
}
