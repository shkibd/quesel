package org.quesel.ui

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.icu.text.ListFormatter
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.quesel.App
import org.quesel.ml.Models
import org.quesel.ml.LocalOcr
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.capture.ReadyHint
import org.quesel.core.capture.ReadyTrigger
import org.quesel.capture.SystemBubble
import org.quesel.capture.A11yState
import org.quesel.capture.Triggers
import org.quesel.capture.accessibilityState
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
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

    /** Cached host counts of the user's lists, for the "Update lists" summary. */
    internal fun blocklistSummary(ctx: Context): String {
        val lists = Blocklist.cached()
        if (lists.isEmpty()) return ctx.getString(R.string.set_no_lists_yet)
        val hosts = lists.sumOf { it.hosts }
        return ctx.resources.getQuantityString(R.plurals.set_blocklists_cached, lists.size, lists.size, hosts)
    }

    /** Shows only the settings that apply to the current choices. */
    internal fun visibility() {
        findPreference<Preference>("theme_custom")?.isVisible = Prefs.themeColor == ThemeColor.CUSTOM
        val f = Prefs.captureFilter
        findPreference<Preference>("capture_palette")?.isVisible = f == CaptureFilter.GLOW
        listOf("capture_c1", "capture_c2", "capture_c3").forEach {
            findPreference<Preference>(it)?.isVisible = f == CaptureFilter.GLOW && Prefs.capturePalette == CapturePalette.CUSTOM
        }
        for ((kind, kd) in Theming.FILTER_COLORS) findPreference<Preference>(kd.first)?.isVisible = f == kind
        findPreference<Preference>("theme_bg_custom")?.isVisible = Prefs.themeBackground == ThemeBackground.CUSTOM
        // These stand or fall with smart selection: without a tap that uses them they are noise.
        listOf("mark_objects", "object_alone").forEach { findPreference<Preference>(it)?.isVisible = Prefs.smartSelect }
        findPreference<Preference>("theme_mode")?.isEnabled = Prefs.themeBackground != ThemeBackground.CUSTOM
        findPreference<Preference>("theme_black")?.isEnabled = Prefs.themeBackground != ThemeBackground.CUSTOM
        listOf("capture_strength", "capture_grain").forEach { findPreference<Preference>(it)?.isVisible = f != CaptureFilter.NONE }
        findPreference<Preference>("pull_action")?.isVisible = Prefs.floatingBar // only the floating bar has the arrow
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
            "web_block_urls", "web_block_extra" -> Blocklist.drop()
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
     * The top row: while Quesel cannot work yet (the service off, or no text recognition) it
     * opens the quick setup; once it can, the accessibility settings. A service Android stopped
     * always goes to those settings, where turning it off and on restarts it.
     */
    private fun showStatus(c: Context, ocrMissing: Boolean) {
        val pref = findPreference<Preference>("status") ?: return
        val assistant = c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
        val state = accessibilityState(c)
        val setup = state != A11yState.STOPPED && (ocrMissing || (state == A11yState.OFF && !assistant))
        // The instruction follows the strips that can actually fire, not a fixed bottom edge.
        val ready = if (state == A11yState.RUNNING) ReadyHint.of(
            Triggers.all.map { ReadyTrigger(it.enabled, it.edgeSide, it.gestureKind) },
            bubble = Prefs.bubbleOn, assistant = assistant,
        ) else null
        pref.title = when {
            state == A11yState.STOPPED -> getString(R.string.set_a11y_stopped)
            setup -> getString(R.string.set_setup_needed)
            else -> getString(R.string.set_ready)
        }
        pref.summary = buildString {
            append(when {
                state == A11yState.STOPPED -> getString(R.string.set_a11y_stopped_hint)
                setup && state == A11yState.OFF -> getString(R.string.set_setup_needed_hint)
                setup -> getString(R.string.set_setup_models_hint)
                state == A11yState.RUNNING -> readyHint(c, ready ?: ReadyHint.None)
                else -> getString(R.string.set_a11y_off_hint)
            })
            if (assistant && ready != ReadyHint.Assistant) append("\n" + getString(R.string.set_assistant_hint))
        }
        // Opening the app is often what restarts a stopped service: look once more after the
        // moment it needs to connect, so the row does not keep a stale warning.
        if (state == A11yState.STOPPED && !rechecked) { rechecked = true; view?.postDelayed(recheck, STOPPED_RECHECK_MS) }
        pref.setOnPreferenceClickListener {
            if (setup) (activity as? SettingsActivity)?.open(QuickSetupFragment())
            else startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }
    }

    /** The whole sentence for [hint]; the edges and the gesture are arguments of one resource. */
    private fun readyHint(c: Context, hint: ReadyHint): String = when (hint) {
        is ReadyHint.Gesture -> {
            val action = c.getString(when (hint.gesture) {
                TriggerGesture.HOLD -> R.string.set_ready_hold_action
                TriggerGesture.DOUBLE -> R.string.set_ready_double_action
                TriggerGesture.SWIPE -> R.string.set_ready_swipe_action
            })
            val edges = edgeNames(c, hint.edges)
            c.getString(if (hint.edges.size == 1) R.string.set_ready_gesture_one else R.string.set_ready_gesture_edges, action, edges)
        }
        is ReadyHint.Mixed -> c.getString(
            if (hint.edges.size == 1) R.string.set_ready_mixed_one else R.string.set_ready_mixed_edges,
            edgeNames(c, hint.edges),
        )
        ReadyHint.Assistant -> c.getString(R.string.set_ready_assistant)
        ReadyHint.Bubble -> c.getString(R.string.set_ready_bubble)
        ReadyHint.None -> c.getString(R.string.set_ready_no_trigger)
    }

    private fun edgeNames(c: Context, edges: List<TriggerEdge>): String =
        ListFormatter.getInstance().format(*edges.map { c.getString(edgeName(it)) }.toTypedArray())

    private fun edgeName(edge: TriggerEdge): Int = when (edge) {
        TriggerEdge.BOTTOM -> R.string.set_edge_name_bottom
        TriggerEdge.TOP -> R.string.set_edge_name_top
        TriggerEdge.LEFT -> R.string.set_edge_name_left
        TriggerEdge.RIGHT -> R.string.set_edge_name_right
    }

    /** Only the start page needs a model directory walk. The search page alone shows host counts. */
    private fun refreshSummaries(c: Context) {
        val my = ++refreshGen
        val app = c.applicationContext
        val models = findPreference<Preference>("models")
        val lists = findPreference<Preference>("web_block_update")
        val traffic = findPreference<Preference>("traffic")
        App.io.execute {
            Net.persistCounters()
            if (models == null && lists == null && traffic == null) return@execute
            // The same snapshot as the models page header, so both count the ocr6t set and the runtime.
            val snap = if (models != null) Models.snapshotBlocking() else null
            val packs = snap?.installed?.size ?: 0
            val used = snap?.usedBytes ?: 0L
            val ready = models == null || LocalOcr.ready
            val summary = if (lists != null) blocklistSummary(app) else null
            App.ui {
                if (!isAdded || my != refreshGen) return@ui
                traffic?.summary = getString(R.string.set_traffic_summary,
                    Formatter.formatShortFileSize(c, Prefs.sp.getLong("stat_sent", 0)),
                    Formatter.formatShortFileSize(c, Prefs.sp.getLong("stat_received", 0)))
                if (models != null) {
                    ocrMissing = !ready
                    showStatus(c, ocrMissing)
                    models.summary = getString(R.string.set_models_summary, packs, Formatter.formatShortFileSize(c, used))
                }
                lists?.summary = summary
            }
        }
    }

    internal fun refresh() {
        val c = requireContext()
        showStatus(c, ocrMissing)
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

/** How long a service that Android restarts when the app opens takes to connect, with margin. */
private const val STOPPED_RECHECK_MS = 1500L
