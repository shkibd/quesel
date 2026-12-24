package org.quesel.core.audio

/**
 * When a sound search looks its recording up. The clock starts with the first sound, not with the
 * recording: the system's permission prompt pauses many players, so the song often starts later.
 * [patienceMs] is how long it waits for that first sound. Times are in milliseconds of one clock.
 */
class ListenPlan(private val startedAt: Long, private val patienceMs: Long) {
    sealed interface Step {
        /** Keep recording. */
        data object Wait : Step
        /** Look up the newest [seconds]; nothing follows a [last] one. */
        data class Lookup(val seconds: Double, val last: Boolean) : Step
        /** Nothing was heard for the whole patience. */
        data object Silent : Step
    }

    private var heardAt = -1L
    private var lookups = 0

    /** Whether the song (or any sound) has started. */
    val heard: Boolean get() = heardAt >= 0

    /** [loud]: whether the last moment before [now] held any sound. */
    fun next(now: Long, loud: Boolean): Step {
        if (!heard) {
            if (!loud) return if (now - startedAt >= patienceMs) Step.Silent else Step.Wait
            heardAt = now
        }
        val at = LOOKUPS.getOrNull(lookups) ?: return Step.Wait
        val seconds = (now - heardAt) / 1_000.0
        if (seconds < at) return Step.Wait
        lookups++
        return Step.Lookup(minOf(seconds, MAX_SECONDS), lookups == LOOKUPS.size)
    }

    /** The user ends the recording at [now]: the seconds worth looking up, null when nothing was heard. */
    fun stop(now: Long): Double? = if (heard) minOf((now - heardAt) / 1_000.0, MAX_SECONDS) else null

    private companion object {
        /** Seconds of sound before each lookup: most songs are named by the first. */
        val LOOKUPS = listOf(5.0, 11.0)
        /** A longer fingerprint does not match better. */
        const val MAX_SECONDS = 12.0
    }
}
