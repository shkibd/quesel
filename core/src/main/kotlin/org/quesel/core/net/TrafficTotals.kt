package org.quesel.core.net

/**
 * Data used, kept from Android's per-app byte counters. Those counters restart at boot, so each
 * reading adds what a counter grew since the previous reading of the same boot.
 */
object TrafficTotals {
    /**
     * What a reading of [now] adds to the total. [base] is the previous reading, null when there is
     * none (first use, or after a reset): that reading only sets the base. On a new boot the counter
     * started from zero, so all of [now] is new.
     */
    fun grown(now: Long, base: Long?, sameBoot: Boolean): Long = when {
        base == null -> 0L
        sameBoot -> (now - base).coerceAtLeast(0)
        else -> now
    }
}
