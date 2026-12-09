package org.quesel.ui

import androidx.preference.EditTextPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.net.Feature
import org.quesel.net.Net

/** Search page: the user's blocklist sources, extras and the WebView data action. */
internal fun SectionFragment.setupBlocklist() {
    findPreference<EditTextPreference>("web_block_urls")?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
        val n = p.text?.lineSequence()?.count { it.trim().let { l -> l.isNotEmpty() && !l.startsWith("#") } } ?: 0
        if (n == 0) "None" else "$n list${if (n == 1) "" else "s"}"
    }
    findPreference<EditTextPreference>("web_block_extra")?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
        val n = org.quesel.core.net.BlocklistParser.parse(p.text.orEmpty()).size
        if (n == 0) "None" else "$n host${if (n == 1) "" else "s"}"
    }
    findPreference<Preference>("web_block_update")?.setOnPreferenceClickListener { p ->
        if (Prefs.blocklistUrls.isEmpty()) { snack("Add a blocklist URL or a preset list first"); return@setOnPreferenceClickListener true }
        if (!Net.allowed(Feature.MODELS)) { snack("Downloads are blocked on this network (Settings → Network → Model downloads)"); return@setOnPreferenceClickListener true }
        p.summary = "Downloading…"
        App.bg.execute {
            val r = runCatching { Blocklist.update() }
            App.ui {
                if (!isAdded) return@ui
                p.summary = blocklistSummary()
                r.onSuccess { infos ->
                    val message = if (infos.isEmpty()) "No lists to download."
                    else infos.joinToString("\n") { "${it.url}\n  ${it.hosts} hosts" } + "\n\nTotal: ${infos.sumOf { it.hosts }} hosts"
                    MaterialAlertDialogBuilder(requireContext()).setTitle("Blocklists updated").setMessage(message)
                        .setPositiveButton("OK", null).show()
                }.onFailure { snack("Update failed: ${it.message}") }
            }
        }
        true
    }
    findPreference<Preference>("web_clear")?.setOnPreferenceClickListener {
        // A short-lived WebView only to reach the shared HTTP cache. A device without a WebView
        // still has cookies and site storage to clear, but the page cache cannot be reached.
        val v = runCatching { android.webkit.WebView(requireContext()) }.getOrNull()
        Web.clearData(v); v?.destroy()
        snack(if (v != null) "Cleared" else "Cookies and site data cleared; the page cache needs a WebView")
        true
    }
}
