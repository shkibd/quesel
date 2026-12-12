package org.quesel.core.verify.jni

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.verify.ocr.VerifyFixtures
import org.quesel.core.verify.ocr.VerifyNcnn

/**
 * A param loaded from memory (the app's bundled ncnn-lat route, `load_param_mem`) must build
 * the same network as the same text loaded from its file: same outputs, same bits, on the same
 * input.
 */
class NcnnParamMemoryTest {
    @Test
    fun memoryParamRunsLikeTheFileParam() {
        val fromFile = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", fromFile != null)
        val dir = File(VerifyFixtures.root, "vision")
        val bytes = File(dir, "picodet.param").readBytes()
        val bin = File(dir, "picodet.bin")
        checkNotNull(fromFile).use { fileNet ->
            NcnnNet(bytes, bin, threads = 1).use { memoryNet ->
                assertEquals(fileNet.outputs, memoryNet.outputs)
                val input = FloatArray(3 * 320 * 320) { ((it * 53) % 16 - 8) / 8f }
                val shape = intArrayOf(1, 3, 320, 320)
                val expected = fileNet.runAll(input, shape)
                val actual = memoryNet.runAll(input, shape)
                assertEquals(expected.size, actual.size)
                for (i in expected.indices) {
                    assertEquals("output $i shape", expected[i].second.toList(), actual[i].second.toList())
                    assertTrue("output $i differs", expected[i].first.contentEquals(actual[i].first))
                }
            }
        }
    }
}
