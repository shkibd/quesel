package org.quesel.core.verify.ocr

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.quesel.core.ocr.ArgbImage

/** Fixtures and synthetic inputs for the independent core-OCR verification. */
object VerifyFixtures {
    val root: File = File(System.getProperty("quesel.fixtures") ?: "core/fixtures")

    val detFile get() = File(root, "ocr/det.onnx")
    val recFile get() = File(root, "ocr/rec_latin.onnx")
    val dictFile get() = File(root, "ocr/rec_latin.yml")
    val imageDir get() = File(root, "ocr/images")

    val available: Boolean get() = detFile.isFile && recFile.isFile && dictFile.isFile

    fun loadImage(file: File): ArgbImage {
        val buffered = ImageIO.read(file) ?: error("cannot decode $file")
        val pixels = IntArray(buffered.width * buffered.height)
        buffered.getRGB(0, 0, buffered.width, buffered.height, pixels, 0, buffered.width)
        return ArgbImage(buffered.width, buffered.height, pixels)
    }

    /** Every PNG the manifest/golden may name, in a stable order. */
    fun fixtureImages(): List<File> =
        imageDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.sortedBy { it.name } ?: emptyList()

    /** Images that exercise the detector on shapes the fixtures do not cover. */
    fun synthetic(): List<Pair<String, ArgbImage>> = listOf(
        "blank" to solid(200, 200, Color.WHITE),
        "one-line" to lineOfBlocks(640, 200, 10, rotatedDegrees = 0.0),
        "rotated" to lineOfBlocks(640, 480, 10, rotatedDegrees = 20.0),
        "tiny" to solid(9, 6, Color(30, 60, 90)),
        "wide" to lineOfBlocks(3200, 160, 20, rotatedDegrees = 0.0),
    )

    private fun solid(width: Int, height: Int, color: Color): ArgbImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try { g.color = color; g.fillRect(0, 0, width, height) } finally { g.dispose() }
        return argb(image)
    }

    private fun lineOfBlocks(width: Int, height: Int, blocks: Int, rotatedDegrees: Double): ArgbImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color.WHITE
            g.fillRect(0, 0, width, height)
            g.color = Color(20, 20, 20)
            g.rotate(Math.toRadians(rotatedDegrees), width / 2.0, height / 2.0)
            val blockWidth = (width * 0.6 / blocks).toInt().coerceAtLeast(4)
            val gap = blockWidth / 2
            val total = blocks * blockWidth + (blocks - 1) * gap
            var x = (width - total) / 2
            val y = height / 2 - height / 12
            val blockHeight = (height / 6).coerceAtLeast(4)
            repeat(blocks) {
                g.fillRect(x, y, blockWidth, blockHeight)
                g.drawLine(x + blockWidth / 4, y - 2, x + blockWidth / 2, y + blockHeight + 2)
                x += blockWidth + gap
            }
        } finally { g.dispose() }
        return argb(image)
    }

    private fun argb(image: BufferedImage): ArgbImage {
        val pixels = IntArray(image.width * image.height)
        image.getRGB(0, 0, image.width, image.height, pixels, 0, image.width)
        return ArgbImage(image.width, image.height, pixels)
    }
}
