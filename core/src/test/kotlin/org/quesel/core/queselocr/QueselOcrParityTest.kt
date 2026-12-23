package org.quesel.core.queselocr

import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.JsonParser

/**
 * Exact host parity for the build linked to the system OpenCV the reference JSONL was produced
 * with (fp16 arithmetic off): for each profile, the JNI result must match the engine's own CLI
 * reference for all 30 parity images, line texts exactly and boxes within one pixel. The test
 * skips (Assume) when the optional system-OpenCV build was not produced by
 * tools/quesel_ocr_jni_host.sh.
 */
class QueselOcrParityTest {
    @Before
    fun setUp() {
        QueselOcrFixtures.assumeBaseFixtures()
        val shim = QueselOcrFixtures.assumeFile("system/libquesel_ocr.so")
        QueselOcrFixtures.assumeFile("system/libncnn.so.1")
        QueselOcrFixtures.assumeFile("libncnn.so.1")
        QueselOcrSystemJni.ensureLoaded(shim)
    }

    @Test
    fun fastProfileMatchesReference() = checkProfile("fast")

    @Test
    fun bestProfileMatchesReference() = checkProfile("best")

    @Test
    fun accurateProfileMatchesReference() = checkProfile("accurate")

    private fun checkProfile(name: String) {
        val models = QueselOcrFixtures.assumeModels()
        val profile = QueselOcrFixtures.assumeFile("profiles/$name.txt")
        val refFile = QueselOcrFixtures.assumeFile("ref-$name.jsonl")
        val records = refFile.readLines().filter { it.isNotBlank() }.map { parseReference(it) }
        val differences = ArrayList<String>()
        QueselOcrEngine.openWith(QueselOcrSystemJni, profile, models, recWorkers = 4).use { engine ->
            for (record in records) {
                val image = QueselOcrFixtures.loadImage(record.image)
                val actual = engine.run(image)
                differences += compare(name, record, actual)
            }
        }
        println("$name: ${records.size} images, ${differences.size} differences")
        for (difference in differences) println("  $difference")
        assertTrue(
            "$name parity differences:\n${differences.joinToString("\n")}",
            differences.isEmpty(),
        )
    }

    private class RefWord(val text: String, val quad: Quad)
    private class RefLine(val text: String, val quad: Quad, val words: List<RefWord>)
    private class RefRecord(
        val image: String,
        val width: Int,
        val height: Int,
        val lines: List<RefLine>,
        val missing: List<String>,
    )

    private fun parseReference(line: String): RefRecord {
        val map = JsonParser(line).parse() as Map<*, *>
        val image = map["image"] as String
        val width = (map["width"] as Number).toInt()
        val height = (map["height"] as Number).toInt()
        val lines = (map["lines"] as List<*>).map { raw ->
            val lineMap = raw as Map<*, *>
            val words = (lineMap["words"] as List<*>).map { rawWord ->
                val wordMap = rawWord as Map<*, *>
                RefWord(wordMap["text"] as String, quad(wordMap["points"]))
            }
            RefLine(lineMap["text"] as String, quad(lineMap["points"]), words)
        }
        val missing = (map["missing_models"] as? List<*>)?.map { it as String }.orEmpty()
        return RefRecord(image, width, height, lines, missing)
    }

    private fun quad(raw: Any?): Quad {
        val points = raw as List<*>
        require(points.size == 4) { "a reference quad must have four points" }
        val xs = FloatArray(4)
        val ys = FloatArray(4)
        for (i in 0 until 4) {
            val point = points[i] as List<*>
            xs[i] = (point[0] as Number).toFloat()
            ys[i] = (point[1] as Number).toFloat()
        }
        return Quad(xs, ys)
    }

    private fun compare(profile: String, expected: RefRecord, actual: QueselOcrResult): List<String> {
        val diffs = ArrayList<String>()
        val where = "$profile/${expected.image}"
        if (expected.width != actual.width || expected.height != actual.height) {
            diffs += "$where size: expected ${expected.width}x${expected.height}, " +
                "got ${actual.width}x${actual.height}"
        }
        if (expected.missing != actual.missingModels) {
            diffs += "$where missing_models: expected ${expected.missing}, got ${actual.missingModels}"
        }
        if (expected.lines.size != actual.lines.size) {
            diffs += "$where line count: expected ${expected.lines.size}, got ${actual.lines.size}"
            return diffs
        }
        for (i in expected.lines.indices) {
            val want = expected.lines[i]
            val got = actual.lines[i]
            if (want.text != got.text) {
                diffs += "$where line $i text: expected '${want.text}', got '${got.text}'"
            }
            compareQuad(diffs, "$where line $i box", want.quad, got.quad)
            if (want.words.size != got.words.size) {
                diffs += "$where line $i word count: expected ${want.words.size}, got ${got.words.size}"
                continue
            }
            for (j in want.words.indices) {
                val expectedWord = want.words[j]
                val actualWord = got.words[j]
                if (expectedWord.text != actualWord.text) {
                    diffs += "$where line $i word $j text: expected '${expectedWord.text}', " +
                        "got '${actualWord.text}'"
                }
                compareQuad(diffs, "$where line $i word $j box", expectedWord.quad, actualWord.quad)
            }
        }
        return diffs
    }

    private fun compareQuad(diffs: MutableList<String>, label: String, expected: Quad, actual: Quad) {
        for (i in 0 until 4) {
            val dx = abs(expected.xs[i] - actual.xs[i])
            val dy = abs(expected.ys[i] - actual.ys[i])
            if (dx > 1.0001f || dy > 1.0001f) {
                diffs += "$label point $i: expected (${expected.xs[i]}, ${expected.ys[i]}), " +
                    "got (${actual.xs[i]}, ${actual.ys[i]})"
            }
        }
    }
}
