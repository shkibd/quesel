package org.quesel.core.audio

/**
 * Turns interleaved 16-bit capture frames (mono or stereo) into mono by averaging the channels.
 * A chunk may end in the middle of a frame: the leftover sample is kept for the next call, so a
 * streaming writer gets the same samples as a one-shot pass.
 */
class Downmix(private val channels: Int) {
    init { require(channels == 1 || channels == 2) { "only mono or stereo is captured" } }

    private var spare = 0
    private var spareSet = false

    /** Writes at most `(len + 1) / channels` mono samples to [out]; returns how many. */
    fun process(input: ShortArray, off: Int = 0, len: Int = input.size - off, out: ShortArray): Int {
        require(off >= 0 && len >= 0 && off + len <= input.size) { "range outside the array" }
        if (channels == 1) {
            require(out.size >= len) { "output array too small" }
            System.arraycopy(input, off, out, 0, len)
            return len
        }
        val count = (len + if (spareSet) 1 else 0) / channels
        require(out.size >= count) { "output array too small" }
        var i = off
        val end = off + len
        var o = 0
        if (spareSet && i < end) {
            out[o++] = ((spare + input[i]) / 2).toShort()
            i++
            spareSet = false
        }
        while (i + 1 < end) {
            out[o++] = ((input[i] + input[i + 1]) / 2).toShort()
            i += 2
        }
        if (i < end) {
            spare = input[i].toInt()
            spareSet = true
        }
        return o
    }

    fun reset() {
        spare = 0
        spareSet = false
    }
}
