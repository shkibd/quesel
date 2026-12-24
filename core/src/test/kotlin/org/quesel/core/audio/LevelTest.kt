package org.quesel.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LevelTest {
    private fun sine(frames: Int, rate: Int, hz: Double, amplitude: Double): ShortArray =
        ShortArray(frames) { (amplitude * sin(2.0 * PI * hz * it / rate)).toInt().toShort() }

    @Test
    fun aFullScaleSineIsMinusThreeDbRms() {
        val s = sine(16_000, 16_000, 1_000.0, 32_767.0)
        assertEquals(-3.01, Level.rmsDbfs(s), 0.05)
        assertEquals(0.0, Level.peakDbfs(s), 0.01)
        assertFalse(Level.isSilent(s))
    }

    @Test
    fun silenceIsNegativeInfinityAndDetected() {
        val zeros = ShortArray(1_000)
        assertEquals(Double.NEGATIVE_INFINITY, Level.rmsDbfs(zeros), 0.0)
        assertEquals(Double.NEGATIVE_INFINITY, Level.peakDbfs(zeros), 0.0)
        assertTrue(Level.isSilent(zeros))
        assertTrue(Level.isSilent(ShortArray(0)))
    }

    @Test
    fun aQuietToneIsSilentBelowTheThreshold() {
        // -60.2 dBFS peak, just below the default threshold.
        val quiet = ShortArray(100) { 32 }
        assertTrue(Level.peakDbfs(quiet) < -60.0)
        assertTrue(Level.isSilent(quiet, -60.0))
        assertFalse(Level.isSilent(quiet, -70.0))
    }

    @Test
    fun rangesAreChecked() {
        val s = ShortArray(4) { 1 }
        assertEquals(Level.rmsDbfs(s, 1, 3), Level.rmsDbfs(s.copyOfRange(1, 4)), 0.0)
    }

    @Test
    fun aQuietRecordingIsRaisedToHalfScale() {
        val raised = Level.raised(shortArrayOf(100, -200, 50))
        assertEquals(listOf(8_192, -16_384, 4_096), raised.map { it.toInt() })
        // The gain has a limit, and a loud or empty recording is left alone.
        assertEquals(listOf(1_000, -1_000), Level.raised(shortArrayOf(1, -1)).map { it.toInt() })
        val loud = shortArrayOf(Short.MIN_VALUE, 3)
        assertSame(loud, Level.raised(loud))
        assertEquals(0, Level.raised(ShortArray(0)).size)
    }
}
