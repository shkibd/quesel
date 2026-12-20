package org.quesel.core.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class ResamplerTest {
    @Test(expected = IllegalArgumentException::class)
    fun rejectsOverflowingRangeBeforeAllocating() {
        Resampler(48_000).process(ShortArray(1), Int.MAX_VALUE, 1, ShortArray(1))
    }

    private fun sine(frames: Int, rate: Int, hz: Double, amplitude: Double = 20_000.0): ShortArray =
        ShortArray(frames) { (amplitude * sin(2.0 * PI * hz * it / rate)).toInt().toShort() }

    private fun rms(samples: ShortArray, from: Int, to: Int): Double {
        var sum = 0.0
        for (i in from until to) sum += samples[i].toDouble() * samples[i]
        return sqrt(sum / (to - from))
    }

    @Test
    fun oneKhzKeepsItsAmplitude() {
        for (rate in intArrayOf(48_000, 44_100)) {
            val input = sine(rate, rate, 1_000.0)
            val out = Resampler.resample(input, rate)
            val inRms = rms(input, rate / 10, rate * 9 / 10)
            val outRms = rms(out, 2_000, 14_000)
            val db = 20.0 * log10(outRms / inRms)
            assertEquals("1 kHz at $rate", 0.0, db, 0.5)
        }
    }

    @Test
    fun sevenKhzIsAttenuatedByAtLeast40Db() {
        for (rate in intArrayOf(48_000, 44_100)) {
            val input = sine(rate, rate, 7_000.0)
            val out = Resampler.resample(input, rate)
            val inRms = rms(input, rate / 10, rate * 9 / 10)
            val outRms = rms(out, 2_000, 14_000)
            val db = 20.0 * log10(outRms / inRms)
            assertTrue("7 kHz at $rate passed at $db dB", db < -40.0)
        }
    }

    @Test
    fun streamingMatchesOneShotExactly() {
        val random = Random(7)
        for (rate in intArrayOf(48_000, 44_100)) {
            val input = sine(rate * 3 / 2, rate, 440.0)
            val oneShot = Resampler.resample(input, rate)
            val streaming = Resampler(rate)
            val chunks = ArrayList<ShortArray>()
            var at = 0
            while (at < input.size) {
                val len = minOf(random.nextInt(1, 4_000), input.size - at)
                val out = ShortArray(len + 300)
                val n = streaming.process(input, at, len, out)
                if (n > 0) chunks += out.copyOf(n)
                at += len
            }
            val tail = ShortArray(4 * 256)
            val n = streaming.flush(tail)
            if (n > 0) chunks += tail.copyOf(n)
            val joined = ShortArray(chunks.sumOf { it.size })
            var o = 0
            for (c in chunks) {
                System.arraycopy(c, 0, joined, o, c.size)
                o += c.size
            }
            assertArrayEquals("chunked vs one-shot at $rate", oneShot, joined)
        }
    }

    @Test
    fun outputLengthTracksTheRateRatio() {
        val out = Resampler.resample(ShortArray(48_000), 48_000)
        assertEquals(16_000.0, out.size.toDouble(), 400.0)
    }
}
