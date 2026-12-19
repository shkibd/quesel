package org.quesel.ui

import androidx.preference.Preference
import org.quesel.audio.AudioTest

/** Sound page: the source list binds itself to `audio_source`; the test row runs a 5 s capture. */
internal fun SectionFragment.setupSound() {
    val test = findPreference<Preference>("audio_test")
    if (test != null) {
        // A rotation recreates this page while a test run is still pending: rebind its result poll.
        AudioTest.attach(this)
        test.setOnPreferenceClickListener {
            AudioTest.start(this)
            true
        }
    }
}
