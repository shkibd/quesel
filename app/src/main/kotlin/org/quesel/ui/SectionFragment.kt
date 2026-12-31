package org.quesel.ui

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.quesel.App
import org.quesel.ml.ModelUpdates
import org.quesel.ml.Models
import org.quesel.ml.LocalOcr
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.SystemBubble
import org.quesel.core.settings.BubbleStyle
import org.quesel.core.settings.CaptureFilter
import org.quesel.core.settings.CapturePalette
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor
import org.quesel.net.Net

/** One settings page, the [SettingsPage] named in its arguments (default: the start page). */
class SectionFragment : M3PreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {
    internal val page get() = SettingsPage.of(arguments?.getString(SettingsPage.ARG)) ?: SettingsPage.ROOT
    internal var pickingAccent = false
    internal val settingsBackup = SettingsBackup(this)
    /** Guards the background model/blocklist summary against an older result winning. */
    private var refreshGen = 0
    /** One later look at a stopped accessibility service per visit (see [refresh]). */
    private var rechecked = false
    /** Whether text recognition is still missing, from the last background look (none yet: assume not). */
    private var ocrMissing = false
    /** Models with a newer version, see [ModelUpdates]. */
    private var updates = 0
    private val recheck = Runnable { if (isAdded) refresh() }

    /**
     * The Android 13+ notification permission; asked only when the Android bubble style is picked.
     * A refusal keeps the overlay bubble.
     */
    internal val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isAdded) return@registerForActivityResult
        Prefs.put("bubble_style", if (granted) BubbleStyle.SYSTEM.wire else BubbleStyle.OVERLAY.wire)
        if (!granted) snack(getString(R.string.set_notifications_off))
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(page.xml, rootKey)
        setup()
        // A hidden row (e.g. "First colour" outside the glow filter) has no visible target.
        arguments?.getString("focus")?.let { k ->
            findPreference<Preference>(k)?.takeIf { it.isVisible }?.let { scrollToPreference(it) }
        }
    }

    /** Stored lists and their hosts, for the "Blocklists" row; null keeps what the row says about itself. */
    private fun blocklistSummary(ctx: Context): String? {
        val lists = Blocklist.cached()
        if (lists.isEmpty()) return null
        val hosts = lists.sumOf { it.hosts }
        return ctx.resources.getQuantityString(R.plurals.set_blocklists_cached, lists.size, lists.size, hosts)
    }

    /** Shows only the settings that apply to the current choices. */
    internal fun visibility() {
        for (key in SettingVisibility.keys) findPreference<Preference>(key)?.isVisible = SettingVisibility.shows(key)
        findPreference<Preference>("theme_mode")?.isEnabled = Prefs.themeBackground != ThemeBackground.CUSTOM
        findPreference<Preference>("theme_black")?.isEnabled = Prefs.themeBackground != ThemeBackground.CUSTOM
        // Android before 13 ignores the marker; only keyboards that honour it can hide the text.
        findPreference<Preference>("copy_sensitive")?.summary =
            if (Build.VERSION.SDK_INT < 33) getString(R.string.set_copy_sensitive_summary_old)
            else getString(R.string.set_copy_sensitive_summary)
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        visibility()
        when (key) {
            "theme_mode" -> AppCompatDelegate.setDefaultNightMode(Theming.nightMode())
            "theme_color", "theme_custom" -> if (!pickingAccent && !colorDialogOpen) activity?.recreate()
            "theme_black" -> activity?.recreate()
            "theme_background", "theme_bg_custom" -> if (!pickingAccent && !colorDialogOpen) {
                val mode = Theming.nightMode()
                if (mode != AppCompatDelegate.getDefaultNightMode()) AppCompatDelegate.setDefaultNightMode(mode) else activity?.recreate()
            }
            "bubble_style" -> { refresh(); if (Prefs.bubbleOn) SystemBubble.show(requireContext()) }
            "web_block_extra" -> Blocklist.drop()
            // "Keep results" set to 0: the kept answers and their screen text go now, not when
            // the next search or sweep would drop them.
            "cache_minutes" -> if (Prefs.cacheMinutes <= 0) App.bg.execute {
                Net.clearCache(); org.quesel.net.CloudOcr.clearCache(); org.quesel.ml.LocalMt.clearCache()
            } else {
                // A shorter time applies to what is kept already: expired entries go now.
                org.quesel.net.AnswerCache.sweep.now(); org.quesel.ml.LocalMt.sweepCache(); org.quesel.net.CloudOcr.sweepCache()
            }
        }
    }

    override fun onStart() { super.onStart(); Prefs.sp.registerOnSharedPreferenceChangeListener(this) }
    override fun onStop() { Prefs.sp.unregisterOnSharedPreferenceChangeListener(this); super.onStop() }

    private fun setup() {
        findPreference<Preference>("bubble_system_settings")?.isVisible = false
        setupActivation()
        setupAppearance()
        setupBlocklist()
        setupSecrets()
        setupHistory()
        setupSound()
        settingsBackup.setup()
        findPreference<Preference>("traffic")?.setOnPreferenceClickListener {
            Net.resetCounters(); refresh(); true
        }
        findPreference<Preference>("about")?.let { it.summary = "${it.summary}\n" + getString(R.string.set_version, org.quesel.BuildConfig.VERSION_NAME) }
        visibility()
    }

    override fun onResume() { super.onResume(); refresh(); refreshTriggerList(); settingsBackup.showPendingReset() }

    override fun onDestroyView() {
        refreshGen++
        super.onDestroyView()
    }

    override fun onPause() {
        super.onPause()
        view?.removeCallbacks(recheck)
        rechecked = false
    }

    /** A colour was accepted: the theme follows it, the capture-filter swatches only redraw. */
    override fun onColorAccepted(p: Preference) {
        when (p.key) {
            "theme_custom" -> relaunchTheme()
            "theme_bg_custom" -> {
                val mode = Theming.nightMode()
                if (mode != AppCompatDelegate.getDefaultNightMode()) AppCompatDelegate.setDefaultNightMode(mode) else relaunchTheme()
            }
        }
    }

    /**
     * The top row opens the quick setup. It asks for it while Quesel cannot work (the service off or
     * stopped, or no text recognition), and has a dot while the page holds choices the user has
     * not seen.
     */
    private fun showSetup(c: Context, ocrMissing: Boolean) {
        val row = findPreference<DotPreference>("quick_setup") ?: return
        val service = ServiceStatus.of(c)
        val setup = ocrMissing || !service.ready
        row.title = getString(when {
            service.stopped -> R.string.set_a11y_stopped
            setup -> R.string.set_setup_needed
            else -> R.string.set_quick_setup
        })
        row.summary = when {
            service.stopped -> getString(R.string.set_a11y_stopped_summary)
            !service.ready -> getString(R.string.set_setup_needed_hint)
            setup -> getString(R.string.set_setup_models_hint)
            updates > 0 -> resources.getQuantityString(R.plurals.set_n_updates, updates, updates)
            else -> getString(R.string.set_quick_setup_summary)
        }
        row.dot = SetupNews.pending
        // Opening the app is often what restarts a stopped service: look once more after the
        // moment it needs to connect, so the row does not keep a stale warning.
        if (service.stopped && !rechecked) { rechecked = true; view?.postDelayed(recheck, ServiceStatus.RECHECK_MS) }
    }

    /** Only the start page needs a model directory walk. The search page alone shows host counts. */
    private fun refreshSummaries(c: Context) {
        val my = ++refreshGen
        val app = c.applicationContext
        val models = findPreference<Preference>("models")
        val lists = findPreference<Preference>("web_block_lists")
        val traffic = findPreference<Preference>("traffic")
        App.io.execute {
            Net.persistCounters()
            if (models == null && lists == null && traffic == null) return@execute
            // The same snapshot as the models page header, so both count the Quesel OCR set and the runtime.
            val snap = if (models != null) Models.snapshotBlocking() else null
            val packs = snap?.count ?: 0
            val used = snap?.usedBytes ?: 0L
            val ready = models == null || LocalOcr.ready
            val newer = if (models != null) ModelUpdates.count() else 0
            val summary = if (lists != null) blocklistSummary(app) else null
            App.ui {
                if (!isAdded || my != refreshGen) return@ui
                traffic?.summary = getString(R.string.set_traffic_summary,
                    Formatter.formatShortFileSize(c, Prefs.sp.getLong("stat_sent", 0)),
                    Formatter.formatShortFileSize(c, Prefs.sp.getLong("stat_received", 0)))
                if (models != null) {
                    ocrMissing = !ready; updates = newer
                    showSetup(c, ocrMissing)
                    models.summary = getString(R.string.set_models_summary, packs, Formatter.formatShortFileSize(c, used))
                }
                lists?.summary = summary ?: getString(R.string.set_blocklists_summary)
            }
        }
    }

    internal fun refresh() {
        val c = requireContext()
        showSetup(c, ocrMissing)
        findPreference<Preference>("edge_excluded")?.summary =
            Prefs.excludedApps.size.let { if (it == 0) getString(R.string.set_none) else resources.getQuantityString(R.plurals.set_n_apps, it, it) }
        refreshSummaries(c)
        val style = Prefs.bubbleStyle
        findPreference<ListPreference>("bubble_style")?.value = Prefs.bubbleStyleId // its summary is the simple provider from the XML
        findPreference<Preference>("bubble_system_settings")?.apply {
            isVisible = style == BubbleStyle.SYSTEM
            if (isVisible) {
                summary = SystemBubble.status(c)
                setOnPreferenceClickListener { SystemBubble.openSettings(c); true }
            }
        }
    }
}
