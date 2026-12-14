package org.quesel.core.audio

/**
 * A RIFF/WAVE file of 16-bit mono PCM, the format recognizers and speech services accept.
 * Quesel keeps the captured audio in memory; encoding is for a service that wants a clip.
 */
object Wav {
    const val HEADER_BYTES = 44

    fun encode(samples: ShortArray, sampleRate: Int): ByteArray {
        require(sampleRate > 0) { "sampleRate must be positive" }
        val dataBytes = samples.size * 2
        val out = ByteArray(HEADER_BYTES + dataBytes)
        var at = 0
        fun ascii(s: String) {
            for (c in s) out[at++] = c.code.toByte()
        }
        fun int(v: Int) {
            out[at++] = v.toByte()
            out[at++] = (v shr 8).toByte()
            out[at++] = (v shr 16).toByte()
            out[at++] = (v shr 24).toByte()
        }
        fun short(v: Int) {
            out[at++] = v.toByte()
            out[at++] = (v shr 8).toByte()
        }
        ascii("RIFF")
        int(36 + dataBytes) // everything after this field
        ascii("WAVE")
        ascii("fmt ")
        int(16) // PCM fmt chunk size
        short(1) // PCM
        short(1) // mono
        int(sampleRate)
        int(sampleRate * 2) // bytes per second
        short(2) // bytes per frame
        short(16) // bits per sample
        ascii("data")
        int(dataBytes)
        for (s in samples) {
            out[at++] = s.toByte()
            out[at++] = (s.toInt() shr 8).toByte()
        }
        return out
    }
}
