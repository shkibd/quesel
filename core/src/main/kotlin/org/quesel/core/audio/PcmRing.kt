package org.quesel.core.audio

/**
 * A fixed-capacity ring of 16-bit mono samples at [sampleRate]. Playback and microphone capture
 * write from their read loop; a recognizer (or the settings test) reads the last few seconds or
 * drains what arrived since its previous look.
 *
 * Overwrites are oldest-first, so a slow reader loses old audio, never the newest. One lock
 * covers every read-check-write: the samples and the absolute sample counters always change
 * together.
 */
class PcmRing(val capacity: Int, val sampleRate: Int = DEFAULT_RATE) {
    companion object {
        const val DEFAULT_RATE = 16_000
    }

    private val lock = Any()
    private val data = ShortArray(capacity)
    /** Absolute index of the oldest kept sample. */
    private var oldest = 0L
    /** Absolute index one past the newest written sample. */
    private var newest = 0L
    /** Bumped by [clear] so readers notice the stream restarted. */
    private var epoch = 0L

    init {
        require(capacity > 0) { "capacity must be positive" }
        require(sampleRate > 0) { "sampleRate must be positive" }
    }

    /** Every sample ever written, including those already overwritten. */
    val totalSamples: Long get() = synchronized(lock) { newest }

    /** Samples kept now, never more than [capacity]. */
    val size: Int get() = synchronized(lock) { (newest - oldest).toInt() }

    fun write(samples: ShortArray, off: Int = 0, len: Int = samples.size - off) {
        require(off >= 0 && len >= 0 && off + len <= samples.size) { "range outside the array" }
        if (len == 0) return
        synchronized(lock) {
            // A write larger than the ring keeps only its newest part: older samples in the same
            // write would be overwritten before anyone could read them anyway. The absolute
            // counter still advances by every sample handed in.
            val keep = minOf(len, capacity)
            val from = off + len - keep
            var at = newest + (len - keep)
            for (i in 0 until keep) {
                data[(at % capacity).toInt()] = samples[from + i]
                at++
            }
            newest += len.toLong()
            if (newest - oldest > capacity) oldest = newest - capacity
        }
    }

    /** A copy of the newest [seconds] of audio, oldest first; shorter when less was written. */
    fun latest(seconds: Double): ShortArray = synchronized(lock) {
        val wanted = (seconds * sampleRate).toLong().coerceIn(0L, capacity.toLong())
        val count = minOf(wanted, newest - oldest)
        val out = ShortArray(count.toInt())
        val from = newest - count
        for (i in 0 until count) out[i.toInt()] = data[((from + i) % capacity).toInt()]
        out
    }

    /** A reader with its own position, for a recognizer that consumes the stream chunk by chunk. */
    fun reader(): Reader = synchronized(lock) { Reader(this) }

    fun clear() = synchronized(lock) {
        // Existing readers start over at the new stream's beginning instead of stalling until
        // newest passes their old position.
        epoch++
        oldest = 0
        newest = 0
    }

    /** One consumer's position in the stream. Independent readers do not affect each other. */
    class Reader internal constructor(private val ring: PcmRing) {
        private var position = 0L
        private var dropped = 0L
        private var epoch = ring.epoch

        /** Samples this reader missed because the writer wrapped past its position. */
        fun droppedSamples(): Long = synchronized(ring.lock) { dropped }

        /**
         * Copies everything written since the last drain into one array and hands it to
         * [consumer], outside the ring's lock. Returns the number of samples passed.
         */
        fun drainTo(consumer: (ShortArray, Int, Int) -> Unit): Int {
            val chunk: ShortArray
            synchronized(ring.lock) {
                if (epoch != ring.epoch) {
                    // The ring was cleared: the old position belongs to a discarded stream.
                    epoch = ring.epoch
                    position = ring.oldest
                }
                val from = maxOf(position, ring.oldest)
                dropped += from - position
                position = from
                val count = (ring.newest - from).toInt()
                if (count <= 0) return 0
                chunk = ShortArray(count)
                for (i in 0 until count) chunk[i] = ring.data[((from + i) % ring.capacity).toInt()]
                position = ring.newest
            }
            consumer(chunk, 0, chunk.size)
            return chunk.size
        }
    }
}
