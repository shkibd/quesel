package org.quesel.core.ui

import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.geom.TurnedBox
import org.quesel.core.ocr.ArgbImage

/**
 * Review 4.2.1-4.2.5: the rewritten colour extraction must return exactly the old code's
 * colours, on seeded synthetic blocks and on the evaluation screenshots. The reference is
 * [OldTextColors], copied verbatim from 421d694.
 */
class TextColorsEquivalenceTest {
    private val fixtures = File(System.getProperty("quesel.fixtures") ?: "core/fixtures")

    @Test
    fun `random blocks keep every colour`() {
        val random = Random(20261211)
        repeat(120) { imageIndex ->
            val image = randomImage(random)
            repeat(5) { boxIndex ->
                val box = randomBox(random, image)
                val old = OldTextColors.of(image, box)
                val now = TextColors.of(image, box)
                assertEquals("image $imageIndex box $boxIndex background", old.background, now.background)
                assertEquals("image $imageIndex box $boxIndex ink", old.ink, now.ink)
            }
        }
    }

    @Test
    fun `random split inputs keep every colour`() {
        val random = Random(99)
        repeat(3000) { index ->
            val ring = List(1 + random.nextInt(120)) { randomColor(random) }
            val inside = List(random.nextInt(400)) { randomColor(random) }
            val old = OldTextColors.split(ring, inside)
            val now = TextColors.split(ring, inside)
            assertEquals("split $index background", old.background, now.background)
            assertEquals("split $index ink", old.ink, now.ink)
        }
    }

    @Test
    fun `eval screenshots keep every colour`() {
        val directories = listOf("eval/synth", "eval/real").map { File(fixtures, it) }
        assumeTrue("the OCR evaluation set is not installed", directories.all { it.isDirectory })
        val images = directories.flatMap { directory ->
            directory.listFiles { file -> file.isFile && file.name.endsWith(".png") }
                ?.sortedBy { it.name } ?: emptyList()
        }
        assumeTrue("the OCR evaluation set is empty", images.isNotEmpty())
        val random = Random(4242)
        for (file in images) {
            val image = loadImage(file)
            repeat(3) { boxIndex ->
                val box = randomBox(random, image)
                val old = OldTextColors.of(image, box)
                val now = TextColors.of(image, box)
                assertEquals("${file.name} box $boxIndex background", old.background, now.background)
                assertEquals("${file.name} box $boxIndex ink", old.ink, now.ink)
            }
        }
    }

    @Test
    fun `tie and even-size cases keep every colour`() {
        val palette = intArrayOf(
            0xFF102030.toInt(), 0xFF405060.toInt(), 0xFF708090.toInt(),
            0xFFA0B0C0.toInt(), 0xFFD0E0F0.toInt(), 0xFF152535.toInt(),
        )
        for (a in palette.indices) for (b in palette.indices) {
            val ring = listOf(palette[a], palette[b])
            for (size in 0..8) {
                val inside = List(size) { palette[(it + a) % palette.size] }
                val old = OldTextColors.split(ring, inside)
                val now = TextColors.split(ring, inside)
                assertEquals("ring $a/$b size $size background", old.background, now.background)
                assertEquals("ring $a/$b size $size ink", old.ink, now.ink)
            }
        }
    }

    @Test
    fun `contrast helpers and luminance are unchanged`() {
        val random = Random(5)
        repeat(5000) {
            val x = randomColor(random)
            val y = randomColor(random)
            assertEquals(bits(OldTextColors.contrast(x, y)), bits(TextColors.contrast(x, y)))
            assertEquals(OldTextColors.readableOn(x), TextColors.readableOn(x))
            assertEquals(OldTextColors.sameInk(x, y), TextColors.sameInk(x, y))
        }
        // Every pair of grey channels goes through every luminance table entry.
        for (a in 0..255) for (b in 0..255) {
            val x = grey(a); val y = grey(b)
            assertEquals(bits(OldTextColors.contrast(x, y)), bits(TextColors.contrast(x, y)))
        }
    }

    private fun bits(value: Double) = java.lang.Double.doubleToRawLongBits(value)

    private fun loadImage(file: File): ArgbImage {
        val buffered = ImageIO.read(file) ?: error("cannot decode ${file.path}")
        val pixels = IntArray(buffered.width * buffered.height)
        buffered.getRGB(0, 0, buffered.width, buffered.height, pixels, 0, buffered.width)
        return ArgbImage(buffered.width, buffered.height, pixels)
    }

    /** Two to four colour bands, a few colour patches and per-pixel noise, as a screen block looks. */
    private fun randomImage(random: Random): ArgbImage {
        val width = 60 + random.nextInt(1021)
        val height = 30 + random.nextInt(171)
        val pixels = IntArray(width * height)
        val colours = IntArray(2 + random.nextInt(3)) { randomColor(random) }
        val cuts = IntArray(colours.size + 1)
        cuts[colours.size] = height
        for (index in 1 until colours.size) cuts[index] = 1 + random.nextInt(height - 1)
        cuts.sort()
        for (y in 0 until height) {
            var band = 0
            while (band + 1 < colours.size && y >= cuts[band + 1]) band++
            val row = y * width
            for (x in 0 until width) pixels[row + x] = colours[band]
        }
        repeat(3) {
            val colour = randomColor(random)
            val left = random.nextInt(width)
            val top = random.nextInt(height)
            val right = (left + 1 + random.nextInt(width - left)).coerceAtMost(width)
            val bottom = (top + 1 + random.nextInt(height - top)).coerceAtMost(height)
            for (y in top until bottom) for (x in left until right) pixels[y * width + x] = colour
        }
        repeat(width * height / 16) {
            val pixel = random.nextInt(pixels.size)
            pixels[pixel] = jitter(pixels[pixel], random)
        }
        return ArgbImage(width, height, pixels)
    }

    private fun randomBox(random: Random, image: ArgbImage): TurnedBox {
        val width = 20f + random.nextFloat() * image.width * 0.8f
        val height = 10f + random.nextFloat() * image.height * 0.8f
        return TurnedBox(
            random.nextFloat() * image.width,
            random.nextFloat() * image.height,
            width,
            height,
            (random.nextFloat() - 0.5f) * 0.6f,
        )
    }

    private fun randomColor(random: Random) = 0xFF000000.toInt() or random.nextInt(0x1000000)

    private fun grey(value: Int) = 0xFF000000.toInt() or (value shl 16) or (value shl 8) or value

    private fun jitter(color: Int, random: Random): Int {
        fun channel(shift: Int) = (((color shr shift) and 0xff) + random.nextInt(17) - 8).coerceIn(0, 255)
        return (0xff shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
