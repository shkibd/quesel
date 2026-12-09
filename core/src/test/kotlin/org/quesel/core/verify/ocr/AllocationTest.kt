package org.quesel.core.verify.ocr

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.util.Random
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.Geometry
import org.quesel.core.ocr.ImageOps
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.ScriptReadGate

/**
 * Finding 13's claim, measured rather than asserted from the source: the per-box/per-line hot
 * paths no longer allocate the scratch objects the old code did. The bounds are loose enough for
 * JIT and GC bookkeeping differences but far below the old per-call cost (the old homography alone
 * allocated about 0.9 KB per line).
 */
class AllocationTest {
    private val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean

    @Test
    fun startAtTopLeftDoesNotAllocate() {
        val random = Random(51)
        val xs = FloatArray(4) { random.nextFloat() * 100 }
        val ys = FloatArray(4) { random.nextFloat() * 100 }
        repeat(20_000) { Geometry.startAtTopLeft(xs, ys) }
        val before = bean.currentThreadAllocatedBytes
        repeat(20_000) { Geometry.startAtTopLeft(xs, ys) }
        val perCall = (bean.currentThreadAllocatedBytes - before) / 20_000.0
        assertTrue("startAtTopLeft allocated $perCall bytes per call", perCall < 16.0)
    }

    @Test
    fun homographyWithCallerScratchDoesNotAllocateTheLinearSystem() {
        val random = Random(52)
        val quad = Quad(floatArrayOf(1f, 90f, 88f, 3f), floatArrayOf(2f, 4f, 40f, 38f))
        val matrix = DoubleArray(72)
        val out = DoubleArray(8)
        repeat(20_000) { ImageOps.homography(quad, 80.0, 36.0, matrix, out) }
        val before = bean.currentThreadAllocatedBytes
        repeat(20_000) { ImageOps.homography(quad, 80.0, 36.0, matrix, out) }
        val perCall = (bean.currentThreadAllocatedBytes - before) / 20_000.0
        // Two DoubleArray(4) corners remain; the old 8x9 array-of-arrays is gone.
        assertTrue("homography allocated $perCall bytes per call", perCall < 256.0)
        assertTrue("homography lost its scratch", matrix[8] != 0.0 || out[2] != 0.0)
    }

    @Test
    fun coversWithACallerBufferDoesNotAllocate() {
        val positions = FloatArray(10) { (it + 0.5f) / 10f }
        val gaps = FloatArray(positions.size - 1)
        repeat(20_000) { ScriptReadGate.covers(positions, gaps) }
        val before = bean.currentThreadAllocatedBytes
        repeat(20_000) { ScriptReadGate.covers(positions, gaps) }
        val perCall = (bean.currentThreadAllocatedBytes - before) / 20_000.0
        assertTrue("covers allocated $perCall bytes per call", perCall < 16.0)
    }
}
