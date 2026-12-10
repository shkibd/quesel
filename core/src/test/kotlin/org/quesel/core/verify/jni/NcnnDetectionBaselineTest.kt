package org.quesel.core.verify.jni

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.verify.ocr.VerifyNcnn

/**
 * Independent baseline for detection: raw ncnn outputs from the new JNI shim must be the outputs
 * the base JNA path produced. The reference (`src/test/resources/verify/picodet-detection.txt`)
 * was recorded from output that matched, byte for byte, a ctypes implementation of the base call
 * sequence (same options, same plane copies, single thread) against the same fixture library,
 * not from the code under test alone.
 *
 * The comparison has a tolerance because ncnn picks its kernels by CPU: a runner with other
 * vector units sums in another order and the last bits differ (an exact hash failed on GitHub's
 * runners). A fault in the copies or the options moves the outputs far more; a change to a single
 * input value can pass, which the exact hash used to catch.
 *
 * The input values are exact in binary (multiples of 1/8), so the reference and this test build
 * the same float bits without any rounding question.
 */
class NcnnDetectionBaselineTest {
    private val names = listOf(
        "transpose_0.tmp_0", "transpose_1.tmp_0", "transpose_2.tmp_0", "transpose_3.tmp_0",
        "transpose_4.tmp_0", "transpose_5.tmp_0", "transpose_6.tmp_0", "transpose_7.tmp_0",
    )

    private val shapes = listOf(
        intArrayOf(1600, 80), intArrayOf(1600, 32), intArrayOf(400, 80), intArrayOf(400, 32),
        intArrayOf(100, 80), intArrayOf(100, 32), intArrayOf(25, 80), intArrayOf(25, 32),
    )

    private val shape4 = intArrayOf(1, 3, 320, 320)
    private val input = FloatArray(3 * 320 * 320) { ((it * 37) % 16 - 8) / 8f }

    /** One output's recorded sum, root mean square and 64 values spread over it. */
    private class Print(val sum: Double, val rms: Double, val samples: DoubleArray)

    private val reference: Map<String, List<Print>> by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/verify/picodet-detection.txt"))
        stream.bufferedReader().readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.trim().split(' ') }
            .groupBy({ it[0] }) { f -> Print(f[2].toDouble(), f[3].toDouble(), DoubleArray(SAMPLES) { f[4 + it].toDouble() }) }
    }

    @Test
    fun everyDetectionOutputMatchesTheBasePath() {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        checkNotNull(net).use { ncnn ->
            assertEquals(names, ncnn.outputs)
            val (first, firstShape) = ncnn.run(input, shape4)
            val all = ncnn.runAll(input, shape4)
            assertEquals(8, all.size)
            val ref = reference.getValue("fp32")
            for (i in all.indices) {
                val (data, shape) = all[i]
                assertEquals("output $i shape", shapes[i].toList(), shape.toList())
                assertEquals("output $i size", shapes[i].fold(1) { a, b -> a * b }, data.size)
                assertClose("output $i", data, ref[i], FP32_TOLERANCE)
            }
            // run() is the first output of runAll(), not a separately recomputed tensor.
            assertArrayEquals(all[0].first, first, 0f)
            assertEquals(shapes[0].toList(), firstShape.toList())
        }
    }

    @Test
    fun fp16OptionsAtLoadAndRunMatchTheBasePath() {
        val param = java.io.File(org.quesel.core.verify.ocr.VerifyFixtures.root, "vision/picodet.param")
        val bin = java.io.File(org.quesel.core.verify.ocr.VerifyFixtures.root, "vision/picodet.bin")
        assumeTrue("PicoDet ncnn fixture is not available", param.isFile && bin.isFile)
        // Bind the shim to the fixture libncnn.so first; NcnnNet's no-path load is the app's.
        val probe = VerifyNcnn.loadPicoDet()
        assumeTrue("ncnn JNI shim could not load", probe != null)
        val plain = checkNotNull(probe).use { it.runAll(input, shape4) }
        NcnnNet.fp16Arith = true
        NcnnNet.fp16Storage = true
        try {
            NcnnNet(param, bin, threads = 1).use { ncnn ->
                val all = ncnn.runAll(input, shape4)
                // The base loaded and ran with the same fp16 flags; this reference comes from the
                // same independent ctypes run with fp16 at load and at run time. fp16 rounds at
                // every layer, so a CPU difference grows more there than in fp32; the flags must
                // still show: the output differs from fp32 on this machine and lies nearer the
                // fp16 reference than the fp32 one.
                val ref16 = reference.getValue("fp16")
                val ref32 = reference.getValue("fp32")
                for (i in all.indices) {
                    val data = all[i].first
                    assertFalse("fp16 output $i equals fp32 output", data.contentEquals(plain[i].first))
                    assertClose("fp16 output $i", data, ref16[i], FP16_TOLERANCE)
                    val to16 = distance(data, ref16[i])
                    val to32 = distance(data, ref32[i])
                    assertTrue("fp16 output $i is $to16 from the fp16 reference, $to32 from fp32", to16 < to32 / 2)
                }
            }
        } finally {
            NcnnNet.fp16Arith = false
            NcnnNet.fp16Storage = false
        }
    }

    @Test
    fun aSecondRunOnTheSameNetGivesTheSameBytes() {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        checkNotNull(net).use { ncnn ->
            val first = ncnn.runAll(input, shape4).map { (data, shape) -> sha256(data) to shape.toList() }
            val second = ncnn.runAll(input, shape4).map { (data, shape) -> sha256(data) to shape.toList() }
            assertEquals(first, second)
            assertTrue(sha256(FloatArray(0)) != first[0].first)
        }
    }

    /** Every sample within [tolerance] times the output's RMS, and the sum and RMS as close. */
    private fun assertClose(what: String, data: FloatArray, ref: Print, tolerance: Double) {
        val limit = tolerance * ref.rms
        for (k in 0 until SAMPLES) {
            val got = data[index(k, data.size)].toDouble()
            assertTrue("$what value $k is $got, reference ${ref.samples[k]}", abs(got - ref.samples[k]) <= limit)
        }
        val sum = data.sumOf { it.toDouble() }
        val rms = sqrt(data.sumOf { it.toDouble() * it } / data.size)
        assertTrue("$what sum is $sum, reference ${ref.sum}", abs(sum - ref.sum) <= limit * data.size)
        assertTrue("$what RMS is $rms, reference ${ref.rms}", abs(rms - ref.rms) <= limit)
    }

    /** Root mean square difference between [data]'s samples and [ref]'s. */
    private fun distance(data: FloatArray, ref: Print): Double {
        val squares = (0 until SAMPLES).sumOf { k ->
            val d = data[index(k, data.size)] - ref.samples[k]
            d * d
        }
        return sqrt(squares / SAMPLES)
    }

    private fun index(k: Int, size: Int) = ((2L * k + 1) * size / (2 * SAMPLES)).toInt()

    private fun sha256(data: FloatArray): String {
        val bytes = ByteBuffer.allocate(data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (value in data) bytes.putFloat(value)
        return MessageDigest.getInstance("SHA-256").digest(bytes.array()).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val SAMPLES = 64
        // Kernels for other vector units change only the last bits; a plane copied one value off
        // moves samples by about 1e-1 of the RMS.
        const val FP32_TOLERANCE = 2e-3
        // fp16 against fp32 differs by up to 3e-2 of the RMS on the recording machine.
        const val FP16_TOLERANCE = 1e-2
    }
}
