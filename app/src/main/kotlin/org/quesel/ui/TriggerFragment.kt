package org.quesel.ui

import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.widget.SearchView
import androidx.core.os.bundleOf
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import java.util.Locale
import org.quesel.R
import org.quesel.capture.Trigger
import org.quesel.capture.nameRes
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen

/** The settings of one screen-edge trigger ([Trigger]), built in code because triggers are dynamic. */
class TriggerFragment : M3PreferenceFragment() {
    private var trigger: Trigger? = null
    private var exclusionNote: Preference? = null
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && trigger?.let { key.startsWith(it.key("")) } == true) syncExclusionNote()
    }

    /**
     * Android keeps the back gesture off at most 200 dp of each side edge (the rest of a longer
     * exclusion is ignored): a side swipe strip longer than that also starts the back gesture.
     */
    private fun syncExclusionNote() {
        val t = trigger ?: return
        val m = resources.displayMetrics
        val lengthDp = t.lengthPct / 100f * maxOf(m.widthPixels, m.heightPixels) / m.density
        exclusionNote?.isVisible = t.gestureOrNull == TriggerGesture.SWIPE && t.vertical && lengthDp > 200f
    }

    override fun onResume() { super.onResume(); org.quesel.Prefs.sp.registerOnSharedPreferenceChangeListener(prefsListener); syncExclusionNote() }
    override fun onPause() { super.onPause(); org.quesel.Prefs.sp.unregisterOnSharedPreferenceChangeListener(prefsListener) }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val t = Trigger(arguments?.getString("id") ?: "1")
        trigger = t
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        fun <P : Preference> P.add(key: String, title: String, default: Any?, summary: String? = null): P {
            this.key = t.key(key); this.title = title; isIconSpaceReserved = false
            summary?.let { this.summary = it }; setDefaultValue(default); screen.addPreference(this); return this
        }
        fun list(key: String, title: String, default: String, names: Array<String>, values: Array<String>) =
            ListPreference(ctx).apply { entries = names; entryValues = values; summaryProvider = ListPreference.SimpleSummaryProvider.getInstance() }
                .add(key, title, default)
        androidx.preference.SwitchPreferenceCompat(ctx).add("enabled", ctx.getString(R.string.set_on), true)
        list("edge", ctx.getString(R.string.set_edge), TriggerEdge.BOTTOM.wire, TriggerEdge.entries.map { ctx.getString(it.nameRes) }.toTypedArray(),
            TriggerEdge.entries.map { it.wire }.toTypedArray())
        list("gesture", ctx.getString(R.string.set_gesture), TriggerGesture.HOLD.wire, resources.getStringArray(R.array.set_trigger_gestures),
            TriggerGesture.entries.map { it.wire }.toTypedArray())
        list("mode", ctx.getString(R.string.set_open_in), CaptureMode.DEFAULT.pref, resources.getStringArray(R.array.set_capture_modes),
            CaptureMode.entries.map { it.pref }.toTypedArray())
        SliderPreference(ctx, 10, 100, 1, ctx.getString(R.string.set_unit_percent)).add("length", ctx.getString(R.string.set_length), 45)
        exclusionNote = Preference(ctx).apply {
            summary = getString(R.string.set_swipe_exclusion_cap); isSelectable = false; isIconSpaceReserved = false
            screen.addPreference(this)
        }
        SliderPreference(ctx, 8, 64, 1, ctx.getString(R.string.set_unit_dp)).add("thickness", ctx.getString(R.string.set_thickness), 20)
        SliderPreference(ctx, -50, 50, 1, ctx.getString(R.string.set_unit_percent)).add("offset", ctx.getString(R.string.set_offset), 0)
        val hold = SliderPreference(ctx, 150, 1500, 50, ctx.getString(R.string.set_unit_ms)).add("hold", ctx.getString(R.string.set_hold_duration), 450)
        val open = list("open", ctx.getString(R.string.set_open_overlay), TriggerOpen.HOLD.wire, resources.getStringArray(R.array.edge_open_names),
            TriggerOpen.entries.map { it.wire }.toTypedArray())
        androidx.preference.SwitchPreferenceCompat(ctx).add("visible", ctx.getString(R.string.set_show_strip), org.quesel.capture.Triggers.VISIBLE, ctx.getString(R.string.set_show_strip_summary))
        androidx.preference.SwitchPreferenceCompat(ctx).add("passthrough", ctx.getString(R.string.set_passthrough), true,
            ctx.getString(R.string.set_passthrough_summary))
        androidx.preference.SwitchPreferenceCompat(ctx).add("haptic", ctx.getString(R.string.set_haptic_feedback), true)
        screen.addPreference(Preference(ctx).apply {
            title = getString(R.string.set_remove_trigger); isIconSpaceReserved = false
            setOnPreferenceClickListener {
                org.quesel.capture.Triggers.remove(t.id); parentFragmentManager.popBackStack(); true
            }
        })
        fun sync(g: TriggerGesture?) { hold.isVisible = g == TriggerGesture.HOLD; open.isVisible = g == TriggerGesture.HOLD }
        sync(t.gestureOrNull)
        findPreference<ListPreference>(t.key("gesture"))?.setOnPreferenceChangeListener { _, v -> sync(TriggerGesture.of(v as String)); true }
        // A search result opens the page scrolled to its own field, not only to the trigger.
        arguments?.getString("focus")?.let { key -> findPreference<Preference>(key)?.takeIf { it.isVisible }?.let { scrollToPreference(it) } }
    }
}
