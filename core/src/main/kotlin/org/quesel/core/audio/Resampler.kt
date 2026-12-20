package org.quesel.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Streaming sample-rate converter for 16-bit mono PCM, e.g. 48 kHz capture to the 16 kHz a
 * recognizer expects. It is a windowed-sinc low-pass applied at [sourceRate] with a rational
 * polyphase decomposition, not decimation: content above the target Nyquist band (a 7 kHz tone
 * at 48 kHz, for example) is filtered out before samples are dropped.
 *
 * [process] keeps its filter history and phase between chunks; feeding a stream in any chunk
 * sizes produces the same samples as one pass (within the final rounding to 16-bit). The
 * resampler delays the signal by half its kernel (128 source samples), which a continuous
 * capture does not care about and [resample] hides with a zero-padded tail.
 */
class Resampler(val sourceRate: Int, val targetRate: Int = DEFAULT_RATE) {
    companion object {
        const val DEFAULT_RATE = 16_000
        /** Per-phase taps: enough for ~40 dB at 7 kHz while keeping 16 kHz output cheap. */
        private const val TAPS = 256
        private val flushZeros = ShortArray(TAPS + 2)
        /** Speech band kept; the transition reaches the 7 kHz stopband well before 8 kHz. */
        private const val CUTOFF_HZ = 6_200.0

        /** One-shot conversion of [input]; the stream's filter tail is included. */
        fun resample(input: ShortArray, sourceRate: Int, targetRate: Int = DEFAULT_RATE): ShortArray {
            val r = Resampler(sourceRate, targetRate)
            val capacity = ((input.size.toLong() + TAPS + 2) * targetRate / sourceRate).toInt() + 8
            val out = ShortArray(capacity)
            var n = r.process(input, 0, input.size, out)
            n += r.flush(out, n)
            return out.copyOf(n)
        }

        private fun gcd(a: Int, b: Int): Int {
            var x = a
            var y = b
            while (y != 0) {
                val t = x % y
                x = y
                y = t
            }
            return x
        }
    }

    /** Interpolation factor of the reduced ratio (upsampled rate / source rate). */
    private val l: Int
    /** Decimation factor of the reduced ratio. */
    private val m: Int
    /** [l] phases, [TAPS] coefficients each, of the low-pass at the upsampled rate. */
    private val coeff: FloatArray

    private var buf = ShortArray(4_096)
    private var size = 0
    /** Absolute source index of `buf[0]`. */
    private var base = 0L
    /** The next output sample's index. */
    private var next = 0L

    init {
        require(sourceRate > 0 && targetRate > 0) { "rates must be positive" }
        val g = gcd(sourceRate, targetRate)
        l = targetRate / g
        m = sourceRate / g
        val n = l * TAPS
        val fc = minOf(CUTOFF_HZ, 0.45 * sourceRate, 0.45 * targetRate)
        // Each phase must sum near 1, so the kernel is scaled per source sample and sampled at
        // the upsampled rate.
        val scale = 2.0 * fc / sourceRate
        val centre = (n - 1) / 2.0
        val step = 1.0 / (l.toDouble() * sourceRate)
        coeff = FloatArray(n) { k ->
            val x = 2.0 * PI * fc * ((k - centre) * step)
            val sinc = if (x == 0.0) 1.0 else sin(x) / x
            val window = if (n == 1) 1.0
            else 0.42 - 0.5 * cos(2.0 * PI * k / (n - 1)) + 0.08 * cos(4.0 * PI * k / (n - 1))
            (scale * sinc * window).toFloat()
        }
    }

    /**
     * Converts the next [len] samples, writing up to the space left in [out] from [outOff] and
     * returning how many samples were written. Call [flush] at the end of the stream.
     */
    fun process(
        input: ShortArray,
        off: Int = 0,
        len: Int = input.size - off,
        out: ShortArray,
        outOff: Int = 0,
    ): Int {
        require(off >= 0 && len >= 0 && off <= input.size - len) { "range outside the array" }
        require(outOff in 0..out.size) { "output offset outside the array" }
        if (len > 0) append(input, off, len)
        return emit(out, outOff)
    }

    /** Emits the filter's tail by feeding silence; returns how many samples were written. */
    fun flush(out: ShortArray, outOff: Int = 0): Int {
        require(outOff in 0..out.size) { "output offset outside the array" }
        append(flushZeros, 0, flushZeros.size)
        return emit(out, outOff)
    }

    private fun append(input: ShortArray, off: Int, len: Int) {
        if (size + len > buf.size) {
            compact()
            if (size + len > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + len))
        }
        System.arraycopy(input, off, buf, size, len)
        size += len
    }

    /** Drops history the next output can no longer reach, so a long stream keeps no more. */
    private fun compact() {
        val keepFrom = maxOf(0L, next * m / l - TAPS + 1)
        if (keepFrom <= base) return
        val drop = minOf((keepFrom - base).toInt(), size)
        if (drop <= 0) return
        System.arraycopy(buf, drop, buf, 0, size - drop)
        size -= drop
        base += drop
    }

    /** Converts every output whose whole kernel lies in the buffered input. */
    private fun emit(out: ShortArray, outOff: Int): Int {
        var n = outOff
        val last = base + size - 1
        while (n < out.size) {
            val mm = next * m
            val q = mm / l
            if (q > last) break
            val phase = (mm % l).toInt()
            var acc = 0.0
            // Earlier samples are silent. Stop at the start of the retained history.
            val count = minOf(TAPS.toLong(), q - base + 1).toInt()
            var index = (q - base).toInt()
            var k = phase
            for (j in 0 until count) {
                acc += coeff[k] * buf[index--]
                k += l
            }
            out[n++] = acc.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            next++
        }
        return n - outOff
    }
}
