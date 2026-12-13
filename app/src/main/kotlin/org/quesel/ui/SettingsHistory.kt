package org.quesel.ui

import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.Prefs
import org.quesel.R
import org.quesel.history.HistoryStore

/** Search-history page: the history screen, its on/off switch, age limit and clear action. */
internal fun SectionFragment.setupHistory() {
    findPreference<Preference>("history")?.setOnPreferenceClickListener {
        startActivity(android.content.Intent(requireContext(), HistoryActivity::class.java)); true
    }
    findPreference<androidx.preference.SwitchPreferenceCompat>("history_on")?.setOnPreferenceChangeListener { _, v ->
        if (v == false) HistoryStore.count { n ->
            // The count runs on the history queue: the page may be gone by now, and the user may
            // have turned history back on while it was pending.
            if (n > 0 && isUiLive && !Prefs.historyOn) MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.set_turn_off_history)
                .setMessage(R.string.set_delete_saved_entries)
                .setPositiveButton(R.string.set_delete) { _, _ ->
                    HistoryStore.clear { ok -> if (!ok && isUiLive) snack(getString(R.string.set_could_not_clear)) }
                }
                .setNegativeButton(R.string.set_keep, null).show()
        }
        true
    }
    findPreference<ListPreference>("history_days")?.setOnPreferenceChangeListener { _, _ ->
        // The new value is stored after this returns: prune once it is.
        view?.post { HistoryStore.prune() }; true
    }
    findPreference<Preference>("history_clear")?.setOnPreferenceClickListener {
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.set_clear_history_question)
            .setMessage(R.string.set_clear_history_message)
            .setPositiveButton(R.string.set_clear) { _, _ -> HistoryStore.clear { ok ->
                if (isUiLive) snack(if (ok) getString(R.string.set_history_cleared) else getString(R.string.set_could_not_clear))
            } }
            .setNegativeButton(R.string.set_cancel, null).show(); true
    }
}

/** Backup page: the controller is registered by [SectionFragment] at construction time. */
internal fun SectionFragment.setupBackup() = settingsBackup.setup()
