package org.quesel.core.ocr

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Prints a canonical dump of the OCR output for every fixture image: detected lines, the merged
 * lines and the paragraph blocks. The dump is compared byte for byte before and after an
 * optimisation (see .oca/ocr-before.txt and .oca/ocr-after.txt); it is not an assertion of
 * quality, only of identity.
 */
class OcrIdentityTest {
    @Test
    fun printsTextAndBoxesForEveryFixtureImage() {
        assumeTrue("OCR fixtures are missing (run tools/fetch_test_models.sh)", Models.available)
        val dir = Fixtures.file("ocr/images")
        val images = dir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.sortedBy { it.name }.orEmpty()
        assumeTrue("no fixture images in $dir", images.isNotEmpty())
        assertTrue("fixture image directory is empty", images.isNotEmpty())
        for (image in images) {
            val pixels = Fixtures.loadImage("ocr/images/${image.name}")
            for (maxSide in listOf(960, 1600)) {
                val lines = Models.ocr.run(pixels, maxSide)
                println("== ${image.name} maxSide=$maxSide lines=${lines.size}")
                dumpLines("line", lines)
                dumpLines("merged", LineMerge.merge(lines))
                val blocks = PaddleOcr.groupBlocks(lines)
                println("== ${image.name} maxSide=$maxSide blocks=${blocks.size}")
                blocks.forEachIndexed { i, block ->
                    println("block $i lines=${block.lines.size}")
                    dumpLines("  block-line", block.lines)
                }
            }
        }
    }

    private fun dumpLines(prefix: String, lines: List<TextLine>) {
        lines.forEachIndexed { i, line ->
            val xs = line.quad.xs.joinToString(",") { it.toString() }
            val ys = line.quad.ys.joinToString(",") { it.toString() }
            val pos = line.charPos.joinToString(",") { it.toString() }
            println("$prefix $i conf=${line.confidence} xs=[$xs] ys=[$ys] pos=[$pos] text=${escape(line.text)}")
        }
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
}
