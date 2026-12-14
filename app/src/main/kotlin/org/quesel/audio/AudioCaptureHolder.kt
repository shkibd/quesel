package org.quesel.audio

import android.annotation.SuppressLint

/** The result of a Settings "Test capture" run: how much was kept and how loud its peak was. */
class AudioTestResult(val seconds: Double, val peakDbfs: Double)

/**
 * The running capture for in-process callers (the settings test now, a recognizer later).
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

    fun stop() {
        capture?.stop()
    }
}
