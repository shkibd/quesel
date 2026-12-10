package org.quesel.core.verify.jni

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.verify.ocr.VerifyNcnn

/**
 * Independent baseline for detection: raw ncnn outputs from the new JNI shim must be byte for
 * byte the outputs the base JNA path produced. The expected hashes were produced by a ctypes
 * implementation of the base call sequence (same options, same plane copies, single thread,
 * fp16 off) against the same fixture library, not by the code under test.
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

    private val hashes = listOf(
        "ee4d9d7e00da0e18b98c7058e95b464810a4ee18fbce0870a0c950a340b4b2fc",
        "92610fc8bfdf52f98f25345b536b642f6227666c34d7e6970ac0d0bb44246d2d",
        "3f3f9f544c021139b9aecc331a2b0faabedfff1c5cff7c67cadc1ae75102c71a",
        "1b003a580e64adec02cc4dcb6229f4a0d4758319c0a4fb2c3dacf7bf35c7e3ef",
        "6b52041ba2a26bb130bfc19ba45719d369b7054ba5263dc06378f578e8272957",
        "62c1cbf4cc5ba5bef002da2a254654308674d1a35b85bc52159f1a33060804bb",
        "611c9de1d09d678d5fbcea9cacfb99b54bb7216383f722803ad0d29190ab3cb8",
        "9fdd54d28bbd8a4d4fe6e46644ada10792ad1b89aa82f1dd65d7786fcc3de8ba",
    )

    private val shape4 = intArrayOf(1, 3, 320, 320)
    private val input = FloatArray(3 * 320 * 320) { ((it * 37) % 16 - 8) / 8f }

    @Test
    fun everyDetectionOutputMatchesTheBasePath() {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        checkNotNull(net).use { ncnn ->
            assertEquals(names, ncnn.outputs)
            val (first, firstShape) = ncnn.run(input, shape4)
            val all = ncnn.runAll(input, shape4)
            assertEquals(8, all.size)
            for (i in all.indices) {
                val (data, shape) = all[i]
                assertEquals("output $i shape", shapes[i].toList(), shape.toList())
                assertEquals("output $i data", hashes[i], sha256(data))
                assertEquals("output $i size", shapes[i].fold(1) { a, b -> a * b }, data.size)
            }
            // run() is the first output of runAll(), not a separately recomputed tensor.
            assertEquals(hashes[0], sha256(first))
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
        probe?.close()
        NcnnNet.fp16Arith = true
        NcnnNet.fp16Storage = true
        try {
            NcnnNet(param, bin, threads = 1).use { ncnn ->
                val all = ncnn.runAll(input, shape4)
                // The base loaded and ran with the same fp16 flags; these hashes come from the
                // same independent ctypes reference run with fp16 at load and at run time.
                val fp16Hashes = listOf(
                    "31e7672ab2387b0e1d82bcebb707655ba7655157ad90ccad8c94d482cc3154b3",
                    "d530cd74a2ff27c01af1c6498666c5bf3077f11ef8518ec35db6ace93c557000",
                    "70f6de2df6f6885eb860266a9aec364d7c358098dda32ee8742c83459b34de30",
                    "19267aebe3f1f5264f11b713be5e5233bd94a09c4a585645c835b95f673fa80b",
                    "4b6f4cdf2bf9d9c0d8c807de3ad09b7931e7c13b79de7238a432610d77d7eccc",
                    "6784781e092f06a9a549ea2ff42a084ae0eeac31d43cd76ccd31a084ee4dd8d9",
                    "1db9bbbaf88d5a9b0ef09f54c5921e9c3dc7f1a48069357b7ed7254232183e48",
                    "6c43ee8c7aa912c523bd95d14d30c131c4d25956fa05454075c07296cff76a7a",
                )
                for (i in all.indices) assertEquals("fp16 output $i", fp16Hashes[i], sha256(all[i].first))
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

    private fun sha256(data: FloatArray): String {
        val bytes = ByteBuffer.allocate(data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (value in data) bytes.putFloat(value)
        return MessageDigest.getInstance("SHA-256").digest(bytes.array()).joinToString("") { "%02x".format(it) }
    }
}
