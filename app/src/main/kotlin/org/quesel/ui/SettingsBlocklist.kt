package org.quesel.ui

import androidx.preference.EditTextPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.net.Net
import org.quesel.runSafely

/** Search page: the user's blocklist sources, extras and the WebView data action. */
internal fun SectionFragment.setupBlocklist() {
    findPreference<EditTextPreference>("web_block_urls")?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
        val n = p.text?.lineSequence()?.count { it.trim().let { l -> l.isNotEmpty() && !l.startsWith("#") } } ?: 0
        if (n == 0) getString(R.string.set_none) else resources.getQuantityString(R.plurals.set_n_lists, n, n)
    }
    findPreference<EditTextPreference>("web_block_extra")?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
        val n = org.quesel.core.net.BlocklistParser.parse(p.text.orEmpty()).size
        if (n == 0) getString(R.string.set_none) else resources.getQuantityString(R.plurals.set_n_hosts, n, n)
    }
    findPreference<Preference>("web_block_update")?.setOnPreferenceClickListener { p ->
        if (Prefs.blocklistUrls.isEmpty()) { snack(getString(R.string.set_blocklist_need_url)); return@setOnPreferenceClickListener true }
        if (!Net.allowed(Feature.MODELS)) { snack(getString(R.string.set_downloads_blocked)); return@setOnPreferenceClickListener true }
        p.summary = getString(R.string.set_downloading)
        App.bg.execute {
            val r = runSafely { Blocklist.update() }
            App.ui {
                if (!isAdded) return@ui
                p.summary = blocklistSummary(requireContext())
                r.onSuccess { infos ->
                    val total = infos.sumOf { it.hosts }
                    val message = if (infos.isEmpty()) getString(R.string.set_no_lists_to_download)
                    else infos.joinToString("\n") { getString(R.string.set_blocklist_line, it.url, it.hosts) } +
                        getString(R.string.set_blocklist_total, total)
                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.set_blocklists_updated).setMessage(message)
                        .setPositiveButton(android.R.string.ok, null).show()
                }.onFailure { snack(getString(R.string.set_update_failed, it.message)) }
            }
        }
        true
    }
    findPreference<Preference>("web_clear")?.setOnPreferenceClickListener {
        fun clear() {
            // A short-lived WebView only to reach the shared HTTP cache. A device without a WebView
            // still has cookies and site storage to clear, but the page cache cannot be reached.
            val v = org.quesel.runSafely { android.webkit.WebView(requireContext()) }.getOrNull()
            // Reported when Android says the cookies are gone, after the retry when its callback
            // was dropped; false offers another try instead of silently blocking page loads.
            org.quesel.runSafely {
                WebClear.clearData(v) { ok ->
                    if (!isAdded) return@clearData
                    if (!ok) snack(getString(R.string.set_clear_site_data_failed), getString(R.string.set_retry)) { clear() }
                    else snack(when {
                        v != null -> getString(R.string.set_cleared)
                        else -> getString(R.string.set_cleared_no_webview)
                    })
                }
            }.onFailure { snack(getString(R.string.set_clear_site_data_failed), getString(R.string.set_retry)) { clear() } }
            v?.destroy()
        }
        clear()
        true
    }
}
