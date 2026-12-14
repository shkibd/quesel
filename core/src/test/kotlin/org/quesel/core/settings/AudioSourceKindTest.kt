package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioSourceKindTest {
    @Test
    fun wireStringsAreStableAndUnknownValuesAreNull() {
        assertEquals("playback", AudioSourceKind.PLAYBACK.wire)
        assertEquals("microphone", AudioSourceKind.MICROPHONE.wire)
        for (kind in AudioSourceKind.entries) assertEquals(kind, AudioSourceKind.of(kind.wire))
        assertNull(AudioSourceKind.of("speaker"))
        assertNull(AudioSourceKind.of(null))
    }
}
