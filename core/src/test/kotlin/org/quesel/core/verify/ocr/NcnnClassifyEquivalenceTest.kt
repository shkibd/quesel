package org.quesel.core.verify.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.CtcScratch

/**
 * The native recognition path ([org.quesel.core.ocr.NcnnNet.classify]) runs the network and does
 * the greedy argmax on the ncnn::Mat. It must give the same per-step ids and scores as the
 * generic path's Kotlin scan over the same output tensor. The PicoDet fixture is used because it
 * is the real ncnn network the desktop has; any 2-D output works for the comparison.
 */
class NcnnClassifyEquivalenceTest {
    @Test
    fun nativeArgmaxMatchesTheKotlinScan() {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        checkNotNull(net).use { ncnn ->
            val shape = intArrayOf(1, 3, 320, 320)
            val input = FloatArray(3 * 320 * 320) { ((it * 37) % 1000) / 1000f }
            val (data, outShape) = ncnn.run(input, shape)
            val steps = outShape[outShape.size - 2]
            val classes = outShape[outShape.size - 1]
            val scratch = CtcScratch(1) // force the grow-and-retry path as well
            val read = ncnn.classify(input, shape, scratch)
            assertEquals("native steps", steps, read)
            assertTrue("scratch grew", scratch.ids.size >= steps)
            var offset = 0
            for (time in 0 until steps) {
                var bestClass = 0
                var bestProbability = data[offset]
                for (c in 1 until classes) {
                    val probability = data[offset + c]
                    if (probability > bestProbability) {
                        bestProbability = probability
                        bestClass = c
                    }
                }
                assertEquals("step $time class", bestClass, scratch.ids[time])
                assertEquals("step $time score", bestProbability, scratch.scores[time], 0f)
                offset += classes
            }
        }
    }
}
