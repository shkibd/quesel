package org.quesel

import android.os.SystemClock

/**
 * One pending cleanup for a cache of screen text, at the moment its earliest entry expires, so
 * expired text leaves memory while the app is idle, not only when the same request comes again.
 * [drop] runs on [App.bg]: it removes what has expired and returns when the next entry expires
 * (on the [SystemClock.elapsedRealtime] clock), or null when nothing is left.
 */
class ExpirySweep(private val drop: () -> Long?) {
    private val lock = Any()
    /** When the pending run is due; [Long.MAX_VALUE] when none is pending. */
    private var pendingAt = Long.MAX_VALUE
    private val run = Runnable { App.bg.execute(::sweep) }

    /** Asks for a cleanup by [at]; an earlier request moves the pending run forward. */
    fun arm(at: Long) = synchronized(lock) {
        if (at >= pendingAt) return@synchronized
        pendingAt = at
        App.main.removeCallbacks(run)
        // A little after the deadline, so the entry is expired when the run looks at it.
        App.main.postDelayed(run, (at - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + SLACK_MS)
    }

    /** Cleans up now, then from the earliest deadline again: after the cache time was shortened. */
    fun now() {
        synchronized(lock) { pendingAt = Long.MAX_VALUE; App.main.removeCallbacks(run) }
        App.bg.execute(::sweep)
    }

    private fun sweep() {
        synchronized(lock) { pendingAt = Long.MAX_VALUE }
        drop()?.let(::arm)
    }

    private companion object { const val SLACK_MS = 250L }
}
