package org.quesel.ui

import android.net.ConnectivityManager
import androidx.annotation.StringRes
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.Policy
import org.quesel.net.Net

/** Why a list or a model cannot be downloaded now, and the setting that would allow it. */
internal enum class DownloadBlock(@StringRes val text: Int, /** Said before anything was tried. */ @StringRes val waiting: Int, val setting: String?) {
    OFFLINE_MODE(R.string.set_blocked_offline_mode, R.string.set_waiting_offline_mode, "offline"),
    TURNED_OFF(R.string.set_blocked_downloads_off, R.string.set_waiting_downloads_off, "net_models"),
    NO_NETWORK(R.string.set_blocked_no_network, R.string.set_waiting_no_network, null),
    METERED(R.string.set_blocked_metered, R.string.set_waiting_metered, "net_models");

    companion object {
        /** Null when a download may start. [Net] decides; this names the reason. */
        fun now(): DownloadBlock? = when {
            Prefs.offline -> OFFLINE_MODE
            Prefs.policy(Feature.MODELS) == Policy.OFF -> TURNED_OFF
            App.instance.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null -> NO_NETWORK
            !Net.allowed(Feature.MODELS) -> METERED
            else -> null
        }
    }
}

/** Says why nothing was downloaded, with a way to the setting that decides it. */
internal fun M3PreferenceFragment.snack(block: DownloadBlock) {
    val setting = block.setting ?: return snack(getString(block.text))
    snack(getString(block.text), getString(R.string.set_blocked_change)) {
        (activity as? SettingsActivity)?.open(SettingsPage.NETWORK.fragment(getString(R.string.set_network_privacy), setting))
    }
}
