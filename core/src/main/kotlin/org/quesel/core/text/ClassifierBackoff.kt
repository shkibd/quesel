package org.quesel.core.text

/**
 * How long the platform text classifier is worth calling on this phone. Its dates and addresses
 * are optional; a device whose system classifier times out must not keep a background worker
 * blocked for a minute per call. Two timeouts within [WINDOW_MS] leave the classifier alone for
 * [PAUSE_MS], so the local patterns answer meanwhile, and then a call tries it again.
 *
 * Pure and process-local: the caller supplies the clock, so the decision is testable with a fake
 * one. [State] is immutable.
 */
object ClassifierBackoff {
    /** A call that took at least this long was the system's timeout, not an answer. */
    const val HUNG_MS = 10_000L

    /** Timeouts further apart than this are not repeated ones. */
    const val WINDOW_MS = 5 * 60_000L

    /** How long the classifier is left alone after repeated timeouts. */
    const val PAUSE_MS = 30 * 60_000L

    /** How many hung calls within the window set the pause. */
    const val LIMIT = 2

    /** Process-local state: the endings of recent hung calls, and the end of a pause. */
    data class State(val hungs: List<Long> = emptyList(), val pausedUntil: Long = 0)

    /** Whether a classifier call may start at [nowMs]. */
    fun allowed(state: State, nowMs: Long): Boolean = nowMs >= state.pausedUntil

    /**
     * The state after a call that ended at [endedMs] and took [tookMs]. A fast call changes
     * nothing; a hung call counts, and [LIMIT] of them within [WINDOW_MS] pause the classifier.
     * The pause starts a fresh count, so the calls after it are judged on their own.
     */
    fun afterCall(state: State, endedMs: Long, tookMs: Long): State {
        if (tookMs < HUNG_MS) return state
        val recent = state.hungs.filter { endedMs - it < WINDOW_MS } + endedMs
        if (recent.size >= LIMIT) return State(emptyList(), endedMs + PAUSE_MS)
        // A pause that has already ended is not carried into the new count.
        return State(recent, if (endedMs < state.pausedUntil) state.pausedUntil else 0)
    }
}
