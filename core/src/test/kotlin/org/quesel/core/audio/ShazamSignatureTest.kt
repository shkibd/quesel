package org.quesel.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.CRC32
import kotlin.math.abs

/** The Kotlin fingerprint against the one SongRec's own Rust code gave for the same samples. */
class ShazamSignatureTest {
    private class Point(val band: Int, val pass: Int, val magnitude: Int, val bin: Int)

    /** Integer arithmetic only, so that the reference program made exactly these samples too. */
    private fun synthetic(): ShortArray {
        var x = 12_345L
        return ShortArray(96_000) { n ->
            x = (x * 1_103_515_245L + 12_345L) and 0x7fffffffL
            var v = ((x shr 16) % 2_001L).toInt() - 1_000
            val step = n / 4_000
            for (p in intArrayOf(37 + step % 11, 13 + step % 7, 5 + step % 3)) {
                val phase = n % (2 * p)
                val tri = if (phase < p) phase else 2 * p - phase
                v += tri * 12_000 / p - 6_000
            }
            v.coerceIn(-32_768, 32_767).toShort()
        }
    }

    private fun decode(uri: String): ByteBuffer {
        val prefix = "data:audio/vnd.shazam.sig;base64,"
        assertTrue(uri.startsWith(prefix))
        return ByteBuffer.wrap(Base64.getDecoder().decode(uri.removePrefix(prefix).trim())).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun points(b: ByteBuffer): List<Point> {
        val out = ArrayList<Point>()
        b.position(56)
        while (b.hasRemaining()) {
            val band = b.int - 0x60030040
            val size = b.int
            val end = b.position() + size
            var pass = 0
            while (b.position() < end) {
                val d = b.get().toInt() and 0xFF
                if (d == 0xFF) { pass = b.int; continue }
                pass += d
                out += Point(band, pass, b.short.toInt() and 0xFFFF, b.short.toInt() and 0xFFFF)
            }
            b.position(end + (4 - size % 4) % 4)
        }
        return out
    }

    /** Both FFTs round differently in the last bits, so a value may differ by a step or two. */
    private fun assertSame(expected: String, actual: String) {
        val a = decode(expected)
        val b = decode(actual)
        for (at in intArrayOf(0, 12, 16, 20, 24, 28, 32, 36, 40, 44, 48)) assertEquals("header at $at", a.getInt(at), b.getInt(at))
        val want = points(a)
        val got = points(b)
        assertTrue("reference has peaks", want.size > 20)
        val missing = want.filterNot { w ->
            got.any { it.band == w.band && it.pass == w.pass && abs(it.bin - w.bin) <= 2 && abs(it.magnitude - w.magnitude) <= 2 }
        }
        assertTrue("${missing.size} of ${want.size} peaks missing, ${got.size} found", missing.size <= want.size / 100)
        assertTrue("${got.size} peaks for ${want.size}", abs(got.size - want.size) <= want.size / 100)
    }

    @Test fun matchesTheReferenceProgram() {
        val expected = checkNotNull(javaClass.getResource("/audio/shazam-synthetic.sig")).readText()
        assertSame(expected, ShazamSignature.uri(synthetic()))
    }

    /** A real recording is not in the repository: -Dquesel.audioSample=DIR with clip.pcm and clip.sig. */
    @Test fun matchesTheReferenceOnARecording() {
        val dir = System.getProperty("quesel.audioSample")?.let(::File)
        assumeTrue("no sample given", dir != null && File(dir, "clip.pcm").exists() && File(dir, "clip.sig").exists())
        val bytes = ByteBuffer.wrap(File(dir, "clip.pcm").readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val pcm = ShortArray(bytes.remaining()).also { bytes.get(it) }
        assertSame(File(dir, "clip.sig").readText(), ShazamSignature.uri(pcm))
    }

    @Test fun headerLengthAndChecksumFitTheContent() {
        val b = decode(ShazamSignature.uri(synthetic()))
        assertEquals(b.capacity() - 48, b.getInt(8))
        assertEquals(b.capacity() - 48, b.getInt(52))
        val crc = CRC32().apply { update(b.array(), 8, b.capacity() - 8) }
        assertEquals(crc.value.toInt(), b.getInt(4))
    }

    @Test fun silenceAndShortClipsHaveNoPeaks() {
        assertTrue(ShazamSignature.peaks(ShortArray(48_000)).all { it.isEmpty() })
        assertTrue(ShazamSignature.peaks(ShortArray(100)).all { it.isEmpty() })
        assertEquals(56, decode(ShazamSignature.uri(ShortArray(0))).capacity())
    }

    @Test fun longPausesUseTheAbsoluteWindowNumber() {
        val peaks = listOf(listOf(ShazamSignature.Peak(3, 10, 20), ShazamSignature.Peak(700, 11, 21)), emptyList(), emptyList(), emptyList())
        val read = points(ByteBuffer.wrap(ShazamSignature.encode(peaks, 0)).order(ByteOrder.LITTLE_ENDIAN))
        assertEquals(listOf(3, 700), read.map { it.pass })
        assertEquals(listOf(20, 21), read.map { it.bin })
    }
}
