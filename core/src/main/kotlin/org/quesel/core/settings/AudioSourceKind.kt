package org.quesel.core.settings

/** What an audio capture listens to; [wire] is the `audio_source` setting. */
enum class AudioSourceKind(val wire: String) {
    /** What the device is playing, captured through a user-approved MediaProjection. */
    PLAYBACK("playback"),

    /** The microphone, for live speech recognition. */
    MICROPHONE("microphone"),
    ;

    companion object {
        fun of(wire: String?): AudioSourceKind? = entries.firstOrNull { it.wire == wire }
    }
}
