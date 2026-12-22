package org.quesel.ui

import android.os.Bundle
import androidx.preference.Preference
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.BlocklistPresets
import org.quesel.core.net.Feature
import org.quesel.net.Net
import org.quesel.runSafely

/**
 * "Add a preset list": each row is a known blocklist with its URL and a one-line description.
 * Tapping one adds its URL to [Prefs.blocklistUrls] and downloads just that list — a tap is the
 * user's request, nothing is fetched in the background.
 */
class BlocklistPresetsFragment : M3PreferenceFragment() {
    override val pageTitle get() = getString(R.string.set_add_preset_list)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        for (preset in BlocklistPresets.all) screen.addPreference(Preference(ctx).apply {
            key = "preset_${preset.name}"
            title = preset.name
            summary = "${preset.description}\n${preset.url}"
            isIconSpaceReserved = false
            isPersistent = false
            setOnPreferenceClickListener { p -> add(preset, p); true }
        })
    }

    private fun add(preset: BlocklistPresets.Preset, p: Preference) {
        val existed = preset.url in Prefs.blocklistUrls
        Prefs.put("web_block_urls", BlocklistPresets.add(Prefs.blocklistUrls, preset.url).joinToString("\n"))
        Blocklist.drop() // this page does not hear the setting change: the list counts from the next page load
        val prefix = "${preset.description}\n${preset.url}\n"
        if (!Net.allowed(Feature.MODELS)) {
            p.summary = prefix + getString(R.string.set_preset_added_blocked)
            snack(getString(R.string.set_preset_blocked_snack, preset.name))
            return
        }
        p.summary = prefix + (if (existed) getString(R.string.set_preset_refresh) else getString(R.string.set_preset_downloading))
        App.bg.execute {
            val r = runSafely { Blocklist.update(listOf(preset.url)) }
            App.ui {
                if (!isAdded) return@ui
                p.summary = prefix + r.fold(
                    { info -> getString(R.string.set_preset_downloaded, info.firstOrNull()?.hosts ?: 0) },
                    { getString(R.string.set_preset_failed, it.message) },
                )
                snack(r.fold({ getString(R.string.set_list_added) }, { getString(R.string.set_list_added_failed, it.message) }))
            }
        }
    }
}
