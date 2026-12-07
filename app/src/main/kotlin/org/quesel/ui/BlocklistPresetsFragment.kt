package org.quesel.ui

import android.os.Bundle
import android.widget.Toast
import androidx.preference.Preference
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.net.BlocklistPresets
import org.quesel.net.Net

/**
 * "Add a preset list": each row is a known blocklist with its URL and a one-line description.
 * Tapping one adds its URL to [Prefs.blocklistUrls] and downloads just that list — a tap is the
 * user's request, nothing is fetched in the background.
 */
class BlocklistPresetsFragment : M3PreferenceFragment() {
    override val pageTitle get() = "Add a preset list"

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
        val prefix = "${preset.description}\n${preset.url}\n"
        if (!Net.allowed(Net.MODELS)) {
            p.summary = prefix + "Added; downloads are blocked by the network settings"
            toast("Added ${preset.name}; downloads are blocked")
            return
        }
        p.summary = prefix + (if (existed) "Already in the list; refreshing…" else "Added; downloading…")
        App.bg.execute {
            val r = runCatching { Blocklist.update(listOf(preset.url)) }
            App.ui {
                if (!isAdded) return@ui
                p.summary = prefix + r.fold(
                    { info -> "Downloaded · ${info.firstOrNull()?.hosts ?: 0} hosts" },
                    { "Added; download failed: ${it.message}" },
                )
                toast(r.fold({ "List added and downloaded" }, { "List added, download failed: ${it.message}" }))
            }
        }
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()
}
