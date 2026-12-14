package org.quesel.ui

import androidx.preference.Preference
import org.quesel.audio.AudioTest

/** Sound page: the source list binds itself to `audio_source`; the test row runs a 5 s capture. */
internal fun SectionFragment.setupSound() {
    findPreference<Preference>("audio_test")?.setOnPreferenceClickListener {
        AudioTest.start(this)
        true
    }
}
