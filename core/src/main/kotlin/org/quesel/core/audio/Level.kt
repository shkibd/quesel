package org.quesel.core.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Loudness of a 16-bit chunk relative to full scale. RMS is the level a meter or a recognizer
 * cares about, peak catches a short click; a silent chunk is [Double.NEGATIVE_INFINITY] dBFS.
 */
object Level {
    /** 16-bit full scale. [Short.MIN_VALUE] is one step larger in magnitude; the peak clamps it. */
    private const val FULL_SCALE = 32_768.0

    fun rmsDbfs(samples: ShortArray, off: Int = 0, len: Int = samples.size - off): Double {
        require(off >= 0 && len >= 0 && off + len <= samples.size) { "range outside the array" }
        if (len == 0) return Double.NEGATIVE_INFINITY
        var sum = 0.0
        for (i in off until off + len) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        val rms = sqrt(sum / len) / FULL_SCALE
        return if (rms <= 0.0) Double.NEGATIVE_INFINITY else 20.0 * log10(rms)
    }

    fun peakDbfs(samples: ShortArray, off: Int = 0, len: Int = samples.size - off): Double {
        require(off >= 0 && len >= 0 && off + len <= samples.size) { "range outside the array" }
        var peak = 0
        for (i in off until off + len) peak = maxOf(peak, abs(samples[i].toInt()))
        if (peak == 0) return Double.NEGATIVE_INFINITY
        return 20.0 * log10(peak / FULL_SCALE)
    }

    /** Whether the chunk's peak is below [thresholdDbfs] (a silent room, not speech or music). */
    fun isSilent(
        samples: ShortArray,
        thresholdDbfs: Double = -60.0,
        off: Int = 0,
        len: Int = samples.size - off,
    ): Boolean = peakDbfs(samples, off, len) < thresholdDbfs
}
