package org.quesel.ui

import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.Prefs
import org.quesel.history.HistoryStore

/** Search-history page: the history screen, its on/off switch, age limit and clear action. */
internal fun SectionFragment.setupHistory() {
    findPreference<Preference>("history")?.setOnPreferenceClickListener {
        startActivity(android.content.Intent(requireContext(), HistoryActivity::class.java)); true
    }
    findPreference<androidx.preference.SwitchPreferenceCompat>("history_on")?.setOnPreferenceChangeListener { _, v ->
        if (v == false) HistoryStore.count { n ->
            if (n > 0 && isAdded) MaterialAlertDialogBuilder(requireContext()).setTitle("Turn off history?")
                .setMessage("Delete the history entries that are already saved?")
                .setPositiveButton("Delete") { _, _ -> HistoryStore.clear { ok -> if (!ok) snack("Could not clear the history") } }
                .setNegativeButton("Keep", null).show()
        }
        true
    }
    findPreference<ListPreference>("history_days")?.setOnPreferenceChangeListener { _, _ ->
        HistoryStore.prune(); true
    }
    findPreference<Preference>("history_clear")?.setOnPreferenceClickListener {
        MaterialAlertDialogBuilder(requireContext()).setTitle("Clear search history?")
            .setMessage("All entries and thumbnails are deleted. This cannot be undone.")
            .setPositiveButton("Clear") { _, _ -> HistoryStore.clear { ok ->
                snack(if (ok) "History cleared" else "Could not clear the history")
            } }
            .setNegativeButton("Cancel", null).show(); true
    }
}

/** Backup page: the controller is registered by [SectionFragment] at construction time. */
internal fun SectionFragment.setupBackup() = settingsBackup.setup()
