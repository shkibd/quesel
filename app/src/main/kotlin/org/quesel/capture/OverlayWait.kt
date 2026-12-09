package org.quesel.capture

import android.os.Handler
import android.os.SystemClock
import org.quesel.App
import org.quesel.ui.LensActivity

/**
 * Waits until the Quesel overlay has closed before a service mode takes its first screenshot.
 * One implementation for live translation and long capture; a newer wait cancels a pending one,
 * so a stopped mode never wakes up to capture.
 */
internal class OverlayWait(private val handler: Handler = App.main) {
    private var token = 0

    fun start(after: () -> Unit) {
        val mine = ++token
        val since = SystemClock.elapsedRealtime()
        fun poll() {
            if (mine != token) return
            val elapsed = SystemClock.elapsedRealtime() - since
            if (elapsed > TIMEOUT_MS || (LensActivity.current == null && elapsed > MIN_DELAY_MS)) after()
            else handler.postDelayed({ poll() }, POLL_MS)
        }
        poll()
    }

    fun cancel() { token++ }

    private companion object {
        const val POLL_MS = 80L
        const val MIN_DELAY_MS = 250L
        const val TIMEOUT_MS = 4000L
    }
}
