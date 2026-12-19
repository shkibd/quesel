package org.quesel.core.verify.jni

import java.io.File
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.CtcScratch
import org.quesel.core.ocr.NcnnJni
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.verify.ocr.VerifyFixtures
import org.quesel.core.verify.ocr.VerifyNcnn

/**
 * The JNI surface of the ncnn shim as the Kotlin layer can reach it: null/zero handles must
 * throw Java exceptions instead of crashing, malformed shapes and indices must be rejected
 * before any native write, the negative-steps grow contract must hold, and a net used from a
 * worker thread that then exits must still close safely (the per-thread allocators and option
 * are thread-local state the net's saved option points at).
 */
class NcnnJniEdgeVerifyTest {
    private val input = FloatArray(3 * 320 * 320) { ((it * 37) % 16 - 8) / 8f }
    private val shape = intArrayOf(1, 3, 320, 320)

    private fun requireFixture() {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        net?.close()
    }

    private fun param() = File(VerifyFixtures.root, "vision/picodet.param")
    private fun bin() = File(VerifyFixtures.root, "vision/picodet.bin")

    private fun newHandle(): Long {
        val h = NcnnJni.netCreate(param().path, bin().path, 1, false, false)
        assertTrue("the fixture net must load", h != 0L)
        return h
    }

    @Test
    fun zeroHandlesThrowJavaExceptionsAndNeverCrash() {
        requireFixture()
        assertNull("no handle: no output names", NcnnJni.netOutputNames(0))
        NcnnJni.netDestroy(0) // the documented no-op; must not touch memory
        assertThrows(IllegalStateException::class.java) {
            NcnnJni.run(0, input, 3, 320, 320, false, false, intArrayOf(0), arrayOfNulls(1), IntArray(5))
        }
        assertThrows(IllegalStateException::class.java) {
            NcnnJni.classify(0, input, 3, 320, 320, false, false, IntArray(1), FloatArray(1))
        }
    }

    @Test
    fun aShapeThatWouldOverflowTheTensorSizeIsRejected() {
        requireFixture()
        val h = newHandle()
        try {
            val ids = IntArray(1)
            val data = arrayOfNulls<FloatArray>(1)
            val shapes = IntArray(5)
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 3, 2_000_000_000, 2_000_000_000, false, false, ids, data, shapes)
            }
        } finally {
            NcnnJni.netDestroy(h)
        }
    }

    @Test
    fun pathsWithAnEmbeddedNulAreRejected() {
        requireFixture()
        assertThrows(IllegalArgumentException::class.java) {
            NcnnJni.netCreate(param().path + "\u0000x", bin().path, 1, false, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NcnnJni.netCreateFromMemory(ByteArray(1), bin().path + "\u0000x", 1, false, false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NcnnJni.load("lib\u0000ncnn.so")
        }
    }

    @Test
    fun aNetworkThatCannotBeLoadedReturnsZero() {
        requireFixture()
        assertEquals(0L, NcnnJni.netCreate("/no/such/model.param", "/no/such/model.bin", 1, false, false))
    }

    @Test
    fun malformedShapesAndIndicesAreRejectedBeforeWriting() {
        requireFixture()
        val h = newHandle()
        try {
            val ids = IntArray(1)
            val data = arrayOfNulls<FloatArray>(1)
            val shapes = IntArray(5)
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 0, 320, 320, false, false, ids, data, shapes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 3, 0, 320, false, false, ids, data, shapes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 3, 320, -320, false, false, ids, data, shapes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, FloatArray(10), 3, 320, 320, false, false, ids, data, shapes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 3, 320, 320, false, false, ids, arrayOfNulls(0), shapes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 3, 320, 320, false, false, ids, data, IntArray(4))
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 3, 320, 320, false, false, intArrayOf(99), data, shapes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.run(h, input, 3, 320, 320, false, false, intArrayOf(-1), data, shapes)
            }
            assertThrows(IllegalArgumentException::class.java) {
                NcnnJni.classify(h, input, 3, 0, 320, false, false, IntArray(1), FloatArray(1))
            }
        } finally {
            NcnnJni.netDestroy(h)
        }
    }

    @Test
    fun aTooSmallClassifyScratchReturnsMinusStepsAndWritesNothing() {
        requireFixture()
        val h = newHandle()
        try {
            val ids = IntArray(7) { 123 }
            val scores = FloatArray(7) { 4.5f }
            val steps = NcnnJni.classify(h, input, 3, 320, 320, false, false, ids, scores)
            assertEquals("first PicoDet output has 1600 steps", -1600, steps)
            assertTrue("ids must be untouched", ids.all { it == 123 })
            assertTrue("scores must be untouched", scores.all { it == 4.5f })
            val grownIds = IntArray(1600)
            val grownScores = FloatArray(1600)
            assertEquals(1600, NcnnJni.classify(h, input, 3, 320, 320, false, false, grownIds, grownScores))
            // Every written class is a valid class index of the 80-class head.
            assertTrue(grownIds.all { it in 0 until 80 })
            assertTrue(grownScores.all { it.isFinite() })
        } finally {
            NcnnJni.netDestroy(h)
        }
    }

    @Test
    fun closedNetRejectsRunsAndClassify() {
        requireFixture()
        val net = checkNotNull(VerifyNcnn.loadPicoDet())
        net.close()
        net.close()
        val scratch = CtcScratch()
        assertThrows(IllegalStateException::class.java) { net.classify(input, shape, scratch) }
        assertThrows(IllegalStateException::class.java) { net.run(input, shape) }
        assertThrows(IllegalStateException::class.java) { net.runAll(input, shape) }
    }

    @Test
    fun aThreadThatClassifiedAndDiedDoesNotBreakTheLaterClose() {
        requireFixture()
        repeat(8) {
            val net = checkNotNull(VerifyNcnn.loadPicoDet())
            val failure = AtomicReference<Throwable>()
            val worker = Thread {
                try {
                    val scratch = CtcScratch()
                    assertEquals(1600, net.classify(input, shape, scratch))
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }
            worker.start()
            worker.join(30_000)
            assertTrue("classify thread stuck", !worker.isAlive)
            assertNull("classify failed: ${failure.get()}", failure.get())
            // The thread and its thread-local allocators/option are gone here; close must still work.
            net.close()
        }
    }

    @Test
    fun twoNetsAlternateOnOneThreadAndCloseIndependently() {
        requireFixture()
        val a = checkNotNull(VerifyNcnn.loadPicoDet())
        val b = checkNotNull(VerifyNcnn.loadPicoDet())
        try {
            val scratchA = CtcScratch()
            val scratchB = CtcScratch()
            repeat(3) {
                assertEquals(1600, a.classify(input, shape, scratchA))
                assertEquals(1600, b.classify(input, shape, scratchB))
            }
            a.close()
            assertEquals(1600, b.classify(input, shape, scratchB))
            b.close()
            assertThrows(IllegalStateException::class.java) { a.classify(input, shape, scratchA) }
        } finally {
            a.close()
            b.close()
        }
    }
}
