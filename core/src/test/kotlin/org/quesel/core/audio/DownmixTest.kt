package org.quesel.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DownmixTest {
    private fun shorts(vararg v: Int) = ShortArray(v.size) { v[it].toShort() }

    @Test
    fun stereoIsAveraged() {
        val out = ShortArray(2)
        val n = Downmix(2).process(shorts(100, 300, -100, 100), out = out)
        assertEquals(2, n)
        assertArrayEquals(shorts(200, 0), out)
    }

    @Test
    fun monoIsCopied() {
        val out = ShortArray(3)
        val n = Downmix(1).process(shorts(1, -2, 3), out = out)
        assertEquals(3, n)
        assertArrayEquals(shorts(1, -2, 3), out)
    }

    @Test
    fun aFrameSplitAcrossChunksIsKept() {
        val down = Downmix(2)
        val first = ShortArray(1)
        assertEquals(1, down.process(shorts(10, 20, 30), out = first))
        assertArrayEquals(shorts(15), first)
        val second = ShortArray(1)
        assertEquals(1, down.process(shorts(40), out = second))
        assertArrayEquals(shorts(35), second)
    }

    @Test
    fun resetDropsTheSpareSample() {
        val down = Downmix(2)
        down.process(shorts(1, 2, 3), out = ShortArray(1))
        down.reset()
        val out = ShortArray(1)
        assertEquals(1, down.process(shorts(4, 5), out = out))
        assertArrayEquals(shorts(4), out)
    }
}
