package org.quesel.ui

import android.graphics.Paint
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import com.google.android.material.R as MaterialR
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.settings.LineTint
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor

/** Appearance page: theme and capture-filter colours, and the pickers that follow them. */
internal fun SectionFragment.setupAppearance() {
    M3PreferenceFragment.COLOR_KEYS.forEach { k ->
        findPreference<EditTextPreference>(k)?.let { p ->
            fun swatch(hex: String?) {
                val c = Theming.parseColor(hex) ?: return
                val size = requireContext().dp(24)
                // The swatch shows the setting's own colour; the ring is a theme role.
                val fill = ShapeDrawable(OvalShape()).apply { paint.color = c }
                val ring = ShapeDrawable(OvalShape()).apply {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = requireContext().dpF(1f)
                    paint.color = requireContext().themeColor(MaterialR.attr.colorOutline)
                }
                p.icon = LayerDrawable(arrayOf(ring, fill)).apply { setLayerSize(0, size, size); setLayerSize(1, size, size) }
            }
            p.isIconSpaceReserved = true
            swatch(p.text)
            p.setOnPreferenceChangeListener { _, v ->
                (Theming.parseColor(v as String) != null).also { ok -> if (ok) swatch(v) }
            }
        }
    }
    // The same for the lines over the screen; nothing has to be redrawn for them.
    for (line in listOf("outline", "lasso")) findPreference<ListPreference>("${line}_color")?.let { p ->
        p.setOnPreferenceChangeListener { _, v ->
            val previous = p.value
            if (v == LineTint.CUSTOM.wire) pickNow("${line}_custom", onCancel = { p.value = previous }, apply = { visibility() })
            true
        }
    }
    // Picking "Custom" as accent opens the colour picker right away.
    findPreference<ListPreference>("theme_color")?.setOnPreferenceChangeListener { _, v ->
        if (v == "custom") {
            val previous = Prefs.themeColor // the preference itself is persisted after this listener
            pickNow("theme_custom",
                onCancel = { findPreference<ListPreference>("theme_color")?.value = previous.wire },
                apply = { relaunchTheme() })
        }
        true
    }
    findPreference<ListPreference>("theme_mode")?.summaryProvider = androidx.preference.Preference.SummaryProvider<ListPreference> {
        if (Prefs.themeBackground == ThemeBackground.CUSTOM) getString(R.string.set_follows_background) else it.entry
    }
    findPreference<ListPreference>("theme_background")?.setOnPreferenceChangeListener { _, v ->
        if (v == "custom") {
            val previous = Prefs.themeBackground
            pickNow("theme_bg_custom",
                onCancel = { findPreference<ListPreference>("theme_background")?.value = previous.wire },
                apply = {
                    val mode = Theming.nightMode()
                    if (mode != AppCompatDelegate.getDefaultNightMode()) AppCompatDelegate.setDefaultNightMode(mode) else relaunchTheme()
                })
        }
        true
    }
}

/**
 * Opens the colour picker for [key] right after "Custom" was chosen; [apply] runs on OK and
 * [onCancel] restores the previous list value while [pickingAccent] still suppresses a redraw.
 */
internal fun SectionFragment.pickNow(key: String, onCancel: () -> Unit = {}, apply: () -> Unit) {
    val p = findPreference<EditTextPreference>(key) ?: return
    pickingAccent = true // re-theme once the picker closes, not under it
    ColorPicker.show(requireContext(), p.title, p.text,
        onCancel = { onCancel(); pickingAccent = false },
        onPick = { hex -> p.text = hex; pickingAccent = false; apply() })
}

/** Recreates the activity for a theme change, but never while it is already going away. */
internal fun SectionFragment.relaunchTheme() {
    val a = activity ?: return
    if (!isAdded || a.isFinishing || a.isChangingConfigurations) return
    a.recreate()
}
