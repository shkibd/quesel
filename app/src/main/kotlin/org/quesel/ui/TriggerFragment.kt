package org.quesel.ui

import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.widget.SearchView
import androidx.core.os.bundleOf
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import org.quesel.R
import org.quesel.capture.Trigger
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen
import java.util.Locale

/** The settings of one screen-edge trigger ([Trigger]), built in code because triggers are dynamic. */
class TriggerFragment : M3PreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val t = Trigger(arguments?.getString("id") ?: "1")
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        fun <P : Preference> P.add(key: String, title: String, default: Any?, summary: String? = null): P {
            this.key = t.key(key); this.title = title; isIconSpaceReserved = false
            summary?.let { this.summary = it }; setDefaultValue(default); screen.addPreference(this); return this
        }
        fun list(key: String, title: String, default: String, names: Array<String>, values: Array<String>) =
            ListPreference(ctx).apply { entries = names; entryValues = values; summaryProvider = ListPreference.SimpleSummaryProvider.getInstance() }
                .add(key, title, default)
        androidx.preference.SwitchPreferenceCompat(ctx).add("enabled", "On", true)
        list("edge", "Edge", TriggerEdge.BOTTOM.wire, TriggerEdge.entries.map { it.label }.toTypedArray(),
            TriggerEdge.entries.map { it.wire }.toTypedArray())
        list("gesture", "Gesture", TriggerGesture.HOLD.wire, arrayOf("Long press", "Double tap", "Swipe in from the edge"),
            TriggerGesture.entries.map { it.wire }.toTypedArray())
        list("mode", "Open in", CaptureMode.DEFAULT.pref, arrayOf("The overlay's start mode", "Select (circle to search)", "Select text", "Translate screen"),
            CaptureMode.entries.map { it.pref }.toTypedArray())
        SliderPreference(ctx, 10, 100, 1, "%").add("length", "Length (of the edge)", 45)
        SliderPreference(ctx, 8, 64, 1, "dp").add("thickness", "Thickness", 20)
        SliderPreference(ctx, -50, 50, 1, "%").add("offset", "Offset from the centre (of the edge)", 0)
        val hold = SliderPreference(ctx, 150, 1500, 50, "ms").add("hold", "Hold duration", 450)
        val open = list("open", "Open the overlay", TriggerOpen.HOLD.wire, resources.getStringArray(R.array.edge_open_names),
            TriggerOpen.entries.map { it.wire }.toTypedArray())
        androidx.preference.SwitchPreferenceCompat(ctx).add("visible", "Show the strip", true, "A faint pill; off = invisible but still active")
        androidx.preference.SwitchPreferenceCompat(ctx).add("passthrough", "Pass short taps through", true,
            "Taps on the strip reach the app underneath (with a double tap trigger, after a short wait)")
        androidx.preference.SwitchPreferenceCompat(ctx).add("haptic", "Haptic feedback", true)
        screen.addPreference(Preference(ctx).apply {
            title = "Remove this trigger"; isIconSpaceReserved = false
            setOnPreferenceClickListener {
                org.quesel.capture.Triggers.remove(t.id); parentFragmentManager.popBackStack(); true
            }
        })
        fun sync(g: TriggerGesture?) { hold.isVisible = g == TriggerGesture.HOLD; open.isVisible = g == TriggerGesture.HOLD }
        sync(t.gestureOrNull)
        findPreference<ListPreference>(t.key("gesture"))?.setOnPreferenceChangeListener { _, v -> sync(TriggerGesture.of(v as String)); true }
    }
}
