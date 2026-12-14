package org.quesel.audio

import android.media.projection.MediaProjection

/** What one capture listens to. Playback needs the user's MediaProjection consent token. */
sealed class AudioSource {
    class Playback(val projection: MediaProjection) : AudioSource()

    object Microphone : AudioSource()
}

/** Why a capture could not start or had to stop; the app turns it into a sentence for the user. */
enum class AudioFailure {
    /** RECORD_AUDIO is missing or was revoked. */
    PERMISSION,

    /** The screen-capture session was refused, missing or revoked. */
    PROJECTION,

    /** No supported AudioRecord format could be opened (device or projection). */
    INIT,

    /** The device read returned an error while capturing. */
    READ,
}

/** What an [AudioCapture] tells its listener; a capture that failed does not also report stopped. */
sealed class CaptureState {
    object Started : CaptureState()
    object Stopped : CaptureState()
    class Failed(val reason: AudioFailure) : CaptureState()
}
