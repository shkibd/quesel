package org.quesel.core.verify.ocr

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.vision.ObjectDetector
import org.quesel.core.vision.PicoDet

/**
 * The shape-paired PicoDet decoder must return exactly what the old positional decoder did on the
 * old export order, and still decode a reordered or reshaped export. The real ncnn model is used
 * when its fixtures are present.
 */
class PicoDetEquivalenceTest {
    private val strides = intArrayOf(8, 16, 32, 64)

    @Test
    fun shapePairingMatchesPositionalDecodingOnTheOldOrder() {
        val random = Random(31)
        repeat(30) { round ->
            val outputs = randomOutputs(random)
            val expected = oldDecodeAll(outputs, 0f, 0f, 1f, 1f, 320, 320)
            val actual = PicoDet.decodeAll(outputs, 0f, 0f, 1f, 1f, 320, 320)
            assertEquals("round $round detection count", expected.size, actual.size)
            for (i in expected.indices) {
                assertEquals("round $round box $i", expected[i].box, actual[i].box)
                assertEquals("round $round score $i", expected[i].score, actual[i].score, 0f)
                assertEquals("round $round label $i", expected[i].label, actual[i].label)
            }
        }
    }

    @Test
    fun aReorderedExportDecodesIdentically() {
        val random = Random(32)
        repeat(10) {
            val outputs = randomOutputs(random)
            val expected = PicoDet.decodeAll(outputs, 0f, 0f, 1f, 1f, 320, 320)
            val actual = PicoDet.decodeAll(outputs.reversed(), 0f, 0f, 1f, 1f, 320, 320)
            assertEquals(expected.size, actual.size)
            for (i in expected.indices) {
                assertEquals(expected[i].box, actual[i].box)
                assertEquals(expected[i].score, actual[i].score, 0f)
                assertEquals(expected[i].label, actual[i].label)
            }
        }
    }

    @Test
    fun threeDimensionalTensorsArePairByShapeToo() {
        val random = Random(33)
        val flat = randomOutputs(random)
        val batched = flat.map { (data, shape) -> data to intArrayOf(1, shape[0], shape[1]) }
        val expected = PicoDet.decodeAll(flat, 0f, 0f, 1f, 1f, 320, 320)
        val actual = PicoDet.decodeAll(batched, 0f, 0f, 1f, 1f, 320, 320)
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals(expected[i].box, actual[i].box)
    }

    @Test
    fun aDetectionClampedPastTheRightEdgeDoesNotThrow() {
        // PicoDet.decode used to call the old clamp with an unclamped left edge: a box whose left
        // edge lands beyond the image threw IllegalArgumentException. The tap must not crash.
        val cls = FloatArray(1600 * 80)
        cls[39 * 80 + 3] = 0.9f // the last anchor of row 0: cx = 39.5 * 8
        val dis = FloatArray(1600 * 32) // uniform softmax: every side is 3.5 * stride = 28 px
        val dets = PicoDet.decode(cls, intArrayOf(1600, 80), dis, intArrayOf(1600, 32), 8,
            90f, 0f, 1f, 1f, 100, 100, 0.3f)
        // No exception; the one-pixel sliver is too small to be a selection and is filtered.
        assertTrue(dets.isEmpty())
        // The old helper threw on the same box, which is the crash this guards against.
        assertThrows(IllegalArgumentException::class.java) { OldGeometry.clamp(Box(378f, 0f, 410f, 32f), 100, 100) }
    }

    @Test
    fun theRealExportHasEightOutputsAndDecodesLikeTheOldPairing() {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        val network = checkNotNull(net)
        try {
            assertEquals(8, network.outputs.size)
            val image = VerifyFixtures.loadImage(java.io.File(VerifyFixtures.root, "vision/pizza.jpg"))
            val (input, ox, oy, side) = picoDetCrop(image, 537.5f, 798.0f)
            val outputs = network.runAll(input, intArrayOf(1, 3, 320, 320))
            assertEquals(8, outputs.size)
            val scale = side / 320f
            val expected = oldDecodeAll(outputs, ox, oy, scale, scale, image.width, image.height)
            val actual = PicoDet.decodeAll(outputs, ox, oy, scale, scale, image.width, image.height)
            assertTrue("the real model should find the pizza", expected.isNotEmpty())
            assertEquals(expected.size, actual.size)
            for (i in expected.indices) {
                assertEquals(expected[i].box, actual[i].box)
                assertEquals(expected[i].score, actual[i].score, 0f)
                assertEquals(expected[i].label, actual[i].label)
            }
            // The constructor enforces the output count at load instead of on every tap.
            ObjectDetector(network)
        } finally {
            network.close()
        }
    }

    /** The same crop `ObjectDetector` feeds the network, rebuilt here to get its raw outputs. */
    private fun picoDetCrop(src: org.quesel.core.ocr.ArgbImage, tapX: Float, tapY: Float): Quadruple {
        val size = 320
        val side = minOf(800, src.width, src.height)
        val ox = (tapX - side / 2f).coerceIn(0f, (src.width - side).toFloat())
        val oy = (tapY - side / 2f).coerceIn(0f, (src.height - side).toFloat())
        val x = org.quesel.core.geom.Weights(side, size)
        val y = org.quesel.core.geom.Weights(side, size)
        val plane = size * size
        val out = FloatArray(3 * plane)
        val x0 = ox.toInt(); val y0 = oy.toInt()
        var o = 0
        for (row in 0 until size) {
            val row0 = (y0 + y.low[row]) * src.width
            val row1 = (y0 + y.high[row]) * src.width
            for (col in 0 until size) {
                val s0 = x0 + x.low[col]; val s1 = x0 + x.high[col]
                val p00 = src.pixels[row0 + s0]; val p10 = src.pixels[row0 + s1]
                val p01 = src.pixels[row1 + s0]; val p11 = src.pixels[row1 + s1]
                val fx = x.weight[col]; val fy = y.weight[row]
                val b = org.quesel.core.geom.bilinear(p00, p10, p01, p11, 0, fx, fy)
                val g = org.quesel.core.geom.bilinear(p00, p10, p01, p11, 8, fx, fy)
                val r = org.quesel.core.geom.bilinear(p00, p10, p01, p11, 16, fx, fy)
                out[o] = b * 0.017429f - 103.53f * 0.017429f
                out[plane + o] = g * 0.017507f - 116.28f * 0.017507f
                out[2 * plane + o] = r * 0.017125f - 123.675f * 0.017125f
                o++
            }
        }
        return Quadruple(out, ox, oy, side.toFloat())
    }

    private data class Quadruple(val input: FloatArray, val ox: Float, val oy: Float, val side: Float)

    private fun randomOutputs(random: Random): List<Pair<FloatArray, IntArray>> =
        strides.flatMap { stride ->
            val n = (320 / stride) * (320 / stride)
            val cls = FloatArray(n * 80) { random.nextFloat() * 0.2f }
            for (k in 0 until 3) cls[random.nextInt(n) * 80 + random.nextInt(80)] = 0.6f + random.nextFloat() * 0.4f
            val dis = FloatArray(n * 32) { random.nextFloat() * 5f }
            listOf(cls to intArrayOf(n, 80), dis to intArrayOf(n, 32))
        }

    private fun oldDecodeAll(
        outputs: List<Pair<FloatArray, IntArray>>,
        originX: Float, originY: Float, scaleX: Float, scaleY: Float,
        width: Int, height: Int,
    ): List<PicoDet.Detection> {
        if (outputs.size < strides.size * 2) return emptyList()
        val all = ArrayList<PicoDet.Detection>()
        for (level in strides.indices) {
            val (cls, cs) = outputs[level * 2]
            val (dis, ds) = outputs[level * 2 + 1]
            all += PicoDet.decode(cls, cs, dis, ds, strides[level], originX, originY, scaleX, scaleY,
                width, height, 0.30f)
        }
        return PicoDet.nms(all)
    }
}
