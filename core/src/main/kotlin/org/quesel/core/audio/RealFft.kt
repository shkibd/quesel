package org.quesel.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Power spectrum of a real signal of [size] samples (a power of two). One instance keeps its
 * tables and work arrays, so a run over a whole clip allocates nothing per window; it is not
 * safe to share between threads.
 */
internal class RealFft(private val size: Int) {
    private val cosines = FloatArray(size / 2) { cos(2.0 * PI * it / size).toFloat() }
    private val sines = FloatArray(size / 2) { sin(2.0 * PI * it / size).toFloat() }
    private val reversed: IntArray
    private val re = FloatArray(size)
    private val im = FloatArray(size)

    init {
        require(size >= 2 && size and (size - 1) == 0) { "size must be a power of two" }
        val bits = Integer.numberOfTrailingZeros(size)
        reversed = IntArray(size) { Integer.reverse(it) ushr (32 - bits) }
    }

    /** Writes `re² + im²` of the bins 0..size/2 to [out]. */
    fun power(input: FloatArray, out: FloatArray) {
        require(input.size == size && out.size == size / 2 + 1) { "wrong array size" }
        for (i in 0 until size) re[reversed[i]] = input[i]
        im.fill(0f)
        var half = 1
        while (half < size) {
            val step = size / (2 * half)
            var start = 0
            while (start < size) {
                for (k in 0 until half) {
                    val wr = cosines[k * step]
                    val wi = -sines[k * step]
                    val a = start + k
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                start += 2 * half
            }
            half *= 2
        }
        for (i in out.indices) out[i] = re[i] * re[i] + im[i] * im[i]
    }
}
