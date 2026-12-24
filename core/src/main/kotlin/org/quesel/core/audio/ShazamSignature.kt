/*
 * The fingerprint algorithm and its binary layout follow SongRec's
 * fingerprinting/algorithm.rs and signature_format.rs, Copyright (C) marin-m and contributors,
 * GPL-3.0-or-later (https://github.com/marin-m/SongRec). Rewritten in Kotlin for Quesel; this
 * file stays under GPL-3.0-or-later and is combined with the AGPL-3.0 app as section 13 allows.
 */
package org.quesel.core.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max

/**
 * The fingerprint Shazam's lookup takes: the loudest points of the clip's spectrum over time, as
 * (time, frequency, loudness) triples. It is computed here so that the recording itself never
 * leaves the phone; speech or music cannot be played back from it.
 */
object ShazamSignature {
    const val SAMPLE_RATE = 16_000

    /** The signature of 16 kHz mono [samples], as the `data:` address the lookup expects. */
    fun uri(samples: ShortArray): String =
        "data:audio/vnd.shazam.sig;base64," + Base64.getEncoder().encodeToString(encode(peaks(samples), samples.size))

    /** One loud point: [pass] counts windows of 128 samples, [bin] is the frequency in 1/64 bins. */
    internal class Peak(val pass: Int, val magnitude: Int, val bin: Int)

    private const val WINDOW = 2_048
    private const val HOP = 128
    private const val BINS = WINDOW / 2 + 1
    /** Spectra kept, a power of two so that a byte-sized index wraps by itself. */
    private const val KEPT = 256
    private const val MASK = KEPT - 1
    /** A point is judged this many windows after it was heard, when its neighbours are known. */
    private const val LAG = 46
    private const val SPREAD_LAG = 49
    private const val MIN_POWER = 1f / 64f
    private const val FLOOR = 0.0000000001f
    private val EARLIER_SPREADS = intArrayOf(1, 3, 6)
    private val BIN_NEIGHBOURS = intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)
    private val TIME_NEIGHBOURS = intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)
    private const val BANDS = 4

    private val HANN = FloatArray(WINDOW) { (0.5 * (1.0 - cos(2.0 * PI * (it + 1) / (WINDOW + 1)))).toFloat() }

    /** The peaks of [samples] in the four frequency bands, each in time order. */
    internal fun peaks(samples: ShortArray): List<List<Peak>> {
        val found = List(BANDS) { ArrayList<Peak>() }
        val fft = RealFft(WINDOW)
        val ring = ShortArray(WINDOW)
        val windowed = FloatArray(WINDOW)
        val spectra = Array(KEPT) { FloatArray(BINS) }
        val spread = Array(KEPT) { FloatArray(BINS) }
        var at = 0
        for (pass in 0 until samples.size / HOP) {
            System.arraycopy(samples, pass * HOP, ring, at, HOP)
            at = (at + HOP) and (WINDOW - 1)
            for (i in 0 until WINDOW) windowed[i] = ring[(i + at) and (WINDOW - 1)] * HANN[i]
            val now = spectra[pass and MASK]
            fft.power(windowed, now)
            for (i in now.indices) now[i] = max(now[i] / (1 shl 17), FLOOR)
            spreadPeaks(now, spread, pass)
            if (pass + 1 >= LAG) collect(spectra, spread, pass + 1, found)
        }
        return found
    }

    /** Widens each peak over the next two bins and into the windows 1, 3 and 6 before it. */
    private fun spreadPeaks(now: FloatArray, spread: Array<FloatArray>, pass: Int) {
        val row = spread[pass and MASK]
        System.arraycopy(now, 0, row, 0, BINS)
        for (i in 0..BINS - 3) row[i] = max(row[i], max(row[i + 1], row[i + 2]))
        for (back in EARLIER_SPREADS) {
            val former = spread[(pass - back) and MASK]
            for (i in 0 until BINS) former[i] = max(former[i], row[i])
        }
    }

    /** Adds the points of the window [LAG] before [done] that are louder than all around them. */
    private fun collect(spectra: Array<FloatArray>, spread: Array<FloatArray>, done: Int, found: List<ArrayList<Peak>>) {
        val row = spectra[(done - LAG) and MASK]
        val wide = spread[(done - SPREAD_LAG) and MASK]
        for (bin in 10..1_014) {
            val power = row[bin]
            if (power < MIN_POWER || power < wide[bin - 1]) continue
            var around = 0f
            for (o in BIN_NEIGHBOURS) around = max(around, wide[bin + o])
            if (power <= around) continue
            for (o in TIME_NEIGHBOURS) around = max(around, spread[(done + o) and MASK][bin - 1])
            if (power <= around) continue
            val magnitude = loudness(power)
            val before = loudness(row[bin - 1])
            val after = loudness(row[bin + 1])
            val curve = magnitude * 2f - before - after
            // The true frequency lies between two bins; the neighbours' loudness says where.
            val shift = ((after - before) * 32f / curve).toInt()
            val exact = (bin * 64 + shift) and 0xFFFF
            val band = band((exact * (16_000f / 2f / 1_024f / 64f)).toInt())
            if (band >= 0) found[band] += Peak(done - LAG, magnitude.toInt().coerceIn(0, 0xFFFF), exact)
        }
    }

    private fun loudness(power: Float): Float = max(ln(power), MIN_POWER) * 1_477.3f + 6_144f

    private fun band(hz: Int): Int = when (hz) {
        in 250..519 -> 0
        in 520..1_449 -> 1
        in 1_450..3_499 -> 2
        in 3_500..5_500 -> 3
        else -> -1
    }

    private const val HEADER = 48

    /** The binary signature: a 48-byte header with a checksum, then one block per band with peaks. */
    internal fun encode(bands: List<List<Peak>>, samples: Int): ByteArray {
        val blocks = ByteArrayOutputStream()
        bands.forEachIndexed { band, peaks ->
            if (peaks.isEmpty()) return@forEachIndexed
            val block = ByteArrayOutputStream()
            var pass = 0
            for (p in peaks) {
                if (p.pass - pass >= 255) {
                    // The gap does not fit a byte: 0xFF announces the absolute window number.
                    block.write(0xFF)
                    block.writeInt(p.pass)
                    pass = p.pass
                }
                block.write(p.pass - pass)
                block.writeShort(p.magnitude)
                block.writeShort(p.bin)
                pass = p.pass
            }
            blocks.writeInt(0x60030040 + band)
            blocks.writeInt(block.size())
            block.writeTo(blocks)
            repeat((4 - block.size() % 4) % 4) { blocks.write(0) }
        }
        val length = 8 + blocks.size() // everything after the header
        val out = ByteBuffer.allocate(HEADER + length).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0xCAFE2580.toInt()).putInt(0).putInt(length).putInt(0x94119C00.toInt())
        out.putInt(0).putInt(0).putInt(0)
        out.putInt(3 shl 27) // the code for 16 kHz
        out.putInt(0).putInt(0)
        out.putInt(samples + (SAMPLE_RATE * 0.24f).toInt())
        out.putInt((15 shl 19) + 0x40000)
        out.putInt(0x40000000).putInt(length)
        out.put(blocks.toByteArray())
        val crc = CRC32().apply { update(out.array(), 8, out.array().size - 8) }
        out.putInt(4, crc.value.toInt())
        return out.array()
    }

    private fun ByteArrayOutputStream.writeShort(v: Int) { write(v); write(v shr 8) }

    private fun ByteArrayOutputStream.writeInt(v: Int) { writeShort(v); writeShort(v shr 16) }
}
