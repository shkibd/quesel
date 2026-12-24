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
    private const val HALF_SCALE = 16_384
    /** 60 dB: beyond it only the converter's own noise is left to raise. */
    private const val MAX_GAIN = 1_000f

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

    /**
     * [samples] with a quiet recording raised to half of full scale. A fingerprint keeps only what
     * stands out from a fixed floor, so a quiet recording of the same sound would lose most of it.
     */
    fun raised(samples: ShortArray): ShortArray {
        var peak = 0
        for (s in samples) peak = maxOf(peak, abs(s.toInt()))
        if (peak == 0 || peak >= HALF_SCALE) return samples
        val gain = minOf(HALF_SCALE.toFloat() / peak, MAX_GAIN)
        // The peak lands on half scale at most: no sample can overflow.
        return ShortArray(samples.size) { (samples[it] * gain).toInt().toShort() }
    }

    /** Whether the chunk's peak is below [thresholdDbfs] (a silent room, not speech or music). */
    fun isSilent(
        samples: ShortArray,
        thresholdDbfs: Double = -60.0,
        off: Int = 0,
        len: Int = samples.size - off,
    ): Boolean = peakDbfs(samples, off, len) < thresholdDbfs
}
