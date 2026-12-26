package org.quesel.ui

import androidx.preference.EditTextPreference
import androidx.preference.Preference
import org.quesel.R
import org.quesel.runSafely

/** Search page: the extra hosts and the WebView data action. */
internal fun SectionFragment.setupBlocklist() {
    findPreference<EditTextPreference>("web_block_extra")?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
        val n = org.quesel.core.net.BlocklistParser.parse(p.text.orEmpty()).size
        if (n == 0) getString(R.string.set_none) else resources.getQuantityString(R.plurals.set_n_hosts, n, n)
    }
    findPreference<Preference>("web_clear")?.setOnPreferenceClickListener {
        fun clear() {
            // A short-lived WebView only to reach the shared HTTP cache. A device without a WebView
            // still has cookies and site storage to clear, but the page cache cannot be reached.
            val v = runSafely { android.webkit.WebView(requireContext()) }.getOrNull()
            // Reported when Android says the cookies are gone, after the retry when its callback
            // was dropped; false offers another try instead of silently blocking page loads.
            runSafely {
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
