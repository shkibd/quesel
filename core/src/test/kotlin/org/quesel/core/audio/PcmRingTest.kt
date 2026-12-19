package org.quesel.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class PcmRingTest {
    private fun shorts(vararg v: Int) = ShortArray(v.size) { v[it].toShort() }

    @Test
    fun overwriteKeepsNewestAndCountsEverything() {
        val ring = PcmRing(8, sampleRate = 1_000)
        ring.write(shorts(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
        assertEquals(10L, ring.totalSamples)
        assertEquals(8, ring.size)
        assertArrayEquals(shorts(3, 4, 5, 6, 7, 8, 9, 10), ring.latest(1.0))
    }

    @Test
    fun latestReturnsOnlyTheRequestedSeconds() {
        val ring = PcmRing(8, sampleRate = 1_000)
        ring.write(shorts(1, 2, 3, 4, 5))
        assertArrayEquals(shorts(1, 2, 3, 4, 5), ring.latest(1.0))
        assertArrayEquals(shorts(3, 4, 5), ring.latest(0.003))
        assertArrayEquals(shorts(5), ring.latest(0.001))
        assertEquals(0, ring.latest(0.0).size)
        assertArrayEquals(shorts(1, 2, 3, 4, 5), ring.latest(10.0))
    }

    @Test
    fun readersKeepTheirOwnPositions() {
        val ring = PcmRing(16, sampleRate = 1_000)
        val a = ring.reader()
        val b = ring.reader()
        ring.write(shorts(1, 2, 3))
        assertArrayEquals(shorts(1, 2, 3), drain(a))
        assertArrayEquals(shortArrayOf(), drain(a))
        assertArrayEquals(shorts(1, 2, 3), drain(b))
        ring.write(shorts(4, 5))
        assertArrayEquals(shorts(4, 5), drain(a))
        assertArrayEquals(shorts(4, 5), drain(b))
        assertEquals(0L, a.droppedSamples())
    }

    @Test
    fun anOverwrittenReaderSkipsToTheOldestSampleAndCountsTheGap() {
        val ring = PcmRing(4, sampleRate = 1_000)
        val reader = ring.reader()
        ring.write(shorts(1, 2, 3, 4, 5, 6))
        assertArrayEquals(shorts(3, 4, 5, 6), drain(reader))
        assertEquals(2L, reader.droppedSamples())
    }

    @Test
    fun clearResetsExistingReadersToTheNewStream() {
        val ring = PcmRing(8, sampleRate = 1_000)
        val busy = ring.reader()
        val idle = ring.reader()
        ring.write(shorts(1, 2, 3, 4))
        assertArrayEquals(shorts(1, 2, 3, 4), drain(busy))
        ring.clear()
        ring.write(shorts(9, 10))
        assertArrayEquals(shorts(9, 10), drain(busy))
        assertArrayEquals(shorts(9, 10), drain(idle))
        assertEquals(0L, busy.droppedSamples())
        assertEquals(0L, idle.droppedSamples())
    }

    @Test
    fun concurrentWriterAndReaderLoseNothingSilently() {
        val ring = PcmRing(1_024, sampleRate = 1_000)
        val reader = ring.reader()
        val done = AtomicBoolean(false)
        val written = AtomicLong(0)
        val consumer = Thread {
            repeat(200) {
                val chunk = ShortArray(1_000) { i -> (it * 1_000 + i).toShort() }
                ring.write(chunk)
                written.addAndGet(chunk.size.toLong())
            }
            done.set(true)
        }
        consumer.start()
        var received = 0L
        while (!done.get()) {
            received += reader.drainTo { _, _, len -> }
            Thread.yield()
        }
        received += reader.drainTo { _, _, len -> }
        consumer.join()
        assertEquals(200_000L, written.get())
        assertTrue("lost samples: $received + ${reader.droppedSamples()} != ${written.get()}",
            received + reader.droppedSamples() == written.get())
    }

    private fun drain(reader: PcmRing.Reader): ShortArray {
        var result = ShortArray(0)
        reader.drainTo { buf, off, len ->
            result = ShortArray(len)
            System.arraycopy(buf, off, result, 0, len)
        }
        return result
    }
}
