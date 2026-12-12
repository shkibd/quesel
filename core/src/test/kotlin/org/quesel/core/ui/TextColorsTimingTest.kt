package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.TurnedBox
import org.quesel.core.ocr.ArgbImage
import kotlin.math.min

/**
 * Review 4.2.1-4.2.5 timing: prints old and new cost of a 1080 x 200 block. It asserts only the
 * result, never the time (a busy machine must not fail the test). Rounds alternate the two
 * implementations and keep the minimum, so a GC pause does not decide the number.
 */
class TextColorsTimingTest {
    private var sink = 0

    @Test
    fun `a 1080x200 block is faster and unchanged`() {
        val image = blockImage()
        val box = TurnedBox(540f, 100f, 1040f, 160f, 0f)
        val before = OldTextColors.of(image, box)
        val after = TextColors.of(image, box)
        assertEquals(before.background, after.background)
        assertEquals(before.ink, after.ink)

        repeat(300) { OldTextColors.of(image, box); TextColors.of(image, box) }
        var old = Double.MAX_VALUE
        var now = Double.MAX_VALUE
        repeat(6) { round ->
            // Alternate which implementation runs first: the other one's allocations must not
            // land in only one measurement.
            if (round % 2 == 0) {
                old = min(old, measure(200) { val c = OldTextColors.of(image, box); c.background xor c.ink })
                now = min(now, measure(200) { val c = TextColors.of(image, box); c.background xor c.ink })
            } else {
                now = min(now, measure(200) { val c = TextColors.of(image, box); c.background xor c.ink })
                old = min(old, measure(200) { val c = OldTextColors.of(image, box); c.background xor c.ink })
            }
        }
        println("K1 TextColors 1080x200 block: old %.4f ms, new %.4f ms (checksum %d)".format(old, now, sink))
    }

    private inline fun measure(iterations: Int, block: () -> Int): Double {
        val start = System.nanoTime()
        var sum = 0
        repeat(iterations) { sum += block() }
        sink += sum
        return (System.nanoTime() - start) / iterations / 1_000_000.0
    }

    /** A block across a page, a red button and a page again, with two-pixel letter strokes. */
    private fun blockImage(): ArgbImage {
        val width = 1080
        val height = 200
        val pixels = IntArray(width * height)
        val page = 0xFFF8F9FA.toInt()
        val button = 0xFFD93025.toInt()
        val ink = 0xFF1A0DAB.toInt()
        for (y in 0 until height) {
            for (x in 0 until width) {
                val ground = if (x in 400 until 700) button else page
                pixels[y * width + x] = when ((x - 20) % 6) {
                    0, 1 -> ink
                    2 -> blend(ink, ground)
                    else -> ground
                }
            }
        }
        return ArgbImage(width, height, pixels)
    }

    private fun blend(a: Int, b: Int): Int {
        fun channel(shift: Int) = (((a shr shift) and 0xff) + ((b shr shift) and 0xff)) / 2
        return (0xff shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
