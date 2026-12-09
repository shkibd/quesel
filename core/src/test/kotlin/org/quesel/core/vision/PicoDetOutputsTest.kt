package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Pairing the eight PicoDet tensors by shape, without a model. */
class PicoDetOutputsTest {
    @Test
    fun decodesOutputsWhoseOrderChanged() {
        // One detection at level 0 (stride 8, 1600 anchors); every class map is 80 wide and every
        // box map 32 wide, so the pairing must follow the shape, not the position.
        val levels = listOf(1600, 400, 100, 25)
        val outputs = levels.flatMap { n ->
            listOf(
                FloatArray(n * 80) to intArrayOf(n, 80),
                FloatArray(n * 32) to intArrayOf(n, 32),
            )
        }.toMutableList()
        outputs[0].first[410 * 80 + 5] = 0.9f
        val ordered = PicoDet.decodeAll(outputs, 0f, 0f, 1f, 1f, 320, 320, 0.3f)
        val reversed = PicoDet.decodeAll(outputs.reversed(), 0f, 0f, 1f, 1f, 320, 320, 0.3f)
        assertEquals(1, ordered.size)
        assertEquals(ordered[0].box, reversed[0].box)
        assertEquals(ordered[0].label, reversed[0].label)
    }

    @Test
    fun aLevelWithoutItsTwoTensorsIsAnError() {
        val levels = listOf(1600, 400, 100, 25)
        val outputs = levels.flatMap { n ->
            listOf(
                FloatArray(n * 80) to intArrayOf(n, 80),
                FloatArray(n * 32) to intArrayOf(n, 32),
            )
        }.toMutableList()
        // A class slot that actually holds a box map: that level has no class tensor, and the
        // decoder must say so instead of returning partial detections.
        outputs[0] = FloatArray(1600 * 32) to intArrayOf(1600, 32)
        assertThrows(IllegalStateException::class.java) {
            PicoDet.decodeAll(outputs, 0f, 0f, 1f, 1f, 320, 320)
        }
        // An export with a head missing is rejected on its count.
        assertThrows(IllegalArgumentException::class.java) {
            PicoDet.decodeAll(outputs.dropLast(1), 0f, 0f, 1f, 1f, 320, 320)
        }
    }
}
