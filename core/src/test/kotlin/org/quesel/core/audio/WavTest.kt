package org.quesel.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavTest {
    @Test
    fun headerDescribes16BitMonoPcm() {
        val samples = ShortArray(3) { (it + 1).toShort() }
        val bytes = Wav.encode(samples, 16_000)
        assertEquals(44 + 6, bytes.size)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, b.getInt(4))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals(16, b.getInt(16))
        assertEquals(1, b.getShort(20).toInt()) // PCM
        assertEquals(1, b.getShort(22).toInt()) // mono
        assertEquals(16_000, b.getInt(24))
        assertEquals(32_000, b.getInt(28))
        assertEquals(2, b.getShort(32).toInt())
        assertEquals(16, b.getShort(34).toInt())
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(6, b.getInt(40))
        assertArrayEquals(samples, ShortArray(3) { b.getShort(44 + it * 2) })
    }

    @Test
    fun emptyInputIsAValidEmptyWave() {
        val bytes = Wav.encode(ShortArray(0), 48_000)
        assertEquals(44, bytes.size)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36, b.getInt(4))
        assertEquals(0, b.getInt(40))
    }
}
