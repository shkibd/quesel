package org.quesel.audio

import android.annotation.SuppressLint

/** The result of a Settings "Test capture" run: how much was kept and how loud its peak was. */
class AudioTestResult(val seconds: Double, val peakDbfs: Double)

/**
 * The running capture for in-process callers (the settings test and the sound search).
 * It holds no Activity or View (a capture only keeps the application context); the service sets
 * and clears it. [lastTest] and [failure] stay after the service stops so the settings page can
 * report what happened.
 */
object AudioCaptureHolder {
    // The capture holds only the application context, never an Activity or View, and the service
    // clears this in onDestroy; the static-field leak warning is a false positive here.
    @SuppressLint("StaticFieldLeak")
    @Volatile var capture: AudioCapture? = null
        internal set

    @Volatile var failure: AudioFailure? = null
        internal set

    @Volatile var lastTest: AudioTestResult? = null
        internal set

    /** When the consent screen or the projection prompt was denied; a Toast already told the user. */
    @Volatile var deniedAt: Long = 0
        internal set

    /** The refusal behind [deniedAt] as a sentence, for a sound search; 0 when nothing was refused. */
    @Volatile var deniedRes: Int = 0
        internal set

    /**
     * The sound search that waits for or uses a capture, 0 for none. The consent screen and the
     * service start nothing for a search that ended meanwhile. Main thread, except for reads.
     */
    @Volatile var search: Long = 0
        private set

    /** The search [capture] records for, 0 for the settings test. */
    @Volatile private var captureSearch: Long = 0

    /** Publishes [cap] as the running capture of search [id]. */
    internal fun publish(cap: AudioCapture, id: Long) {
        captureSearch = id
        capture = cap
    }

    /** The capture of search [id]; one still ending for an earlier search does not count. */
    fun captureFor(id: Long): AudioCapture? = capture?.takeIf { captureSearch == id }

    fun beginSearch(id: Long) {
        failure = null
        deniedRes = 0
        search = id
    }

    /** Ends search [id]; false when it already ended or a newer one took its place. */
    fun endSearch(id: Long): Boolean {
        if (search != id) return false
        search = 0
        return true
    }

    fun stop() {
        capture?.stop()
    }
}
