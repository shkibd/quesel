package org.quesel.core.ocr

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import org.junit.Assert.assertTrue
import org.junit.Test

/** `recWidth` is a sort key (ReadPool, ScriptReadGate); it must not allocate per comparison. */
class RecognizerAllocationTest {
    @Test
    fun recWidthDoesNotAllocate() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val quad = Quad(floatArrayOf(1f, 300f, 298f, 3f), floatArrayOf(2f, 4f, 80f, 78f))
        repeat(20_000) { PaddleRecognizer.recWidth(quad) }
        val before = bean.currentThreadAllocatedBytes
        repeat(20_000) { PaddleRecognizer.recWidth(quad) }
        val perCall = (bean.currentThreadAllocatedBytes - before) / 20_000.0
        assertTrue("recWidth allocated $perCall bytes per call", perCall < 16.0)
    }
}
