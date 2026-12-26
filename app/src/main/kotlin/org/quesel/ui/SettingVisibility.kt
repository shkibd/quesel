package org.quesel.ui

import org.quesel.Prefs
import org.quesel.core.settings.BubbleStyle
import org.quesel.core.settings.CaptureFilter
import org.quesel.core.settings.CapturePalette
import org.quesel.core.settings.LineTint
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor
import org.quesel.runSafely

/**
 * The settings that only appear with some choices of other settings. Their page and the settings
 * search both ask here, so the search never offers a row its page hides.
 */
internal object SettingVisibility {
    private val RULES: Map<String, () -> Boolean> = buildMap {
        put("theme_custom") { Prefs.themeColor == ThemeColor.CUSTOM }
        put("theme_bg_custom") { Prefs.themeBackground == ThemeBackground.CUSTOM }
        put("capture_palette") { Prefs.captureFilter == CaptureFilter.GLOW }
        for (key in listOf("capture_c1", "capture_c2", "capture_c3"))
            put(key) { Prefs.captureFilter == CaptureFilter.GLOW && Prefs.capturePalette == CapturePalette.CUSTOM }
        for (key in listOf("capture_strength", "capture_grain")) put(key) { Prefs.captureFilter != CaptureFilter.NONE }
        for ((filter, color) in Theming.FILTER_COLORS) put(color.first) { Prefs.captureFilter == filter }
        // These stand or fall with smart selection: without a tap that uses them they are noise.
        for (key in listOf("circle_objects", "mark_objects", "object_alone")) put(key) { Prefs.smartSelect }
        for (key in listOf("outline_color", "outline_glow", "outline_width", "outline_time")) put(key) { Prefs.smartSelect && Prefs.markObjects }
        put("outline_custom") { Prefs.smartSelect && Prefs.markObjects && custom("outline_color") }
        put("lasso_custom") { custom("lasso_color") }
        put("text_ready") { Prefs.preRead } // there are no words to offer without the read
        put("provider_look") { !Prefs.compactOptions } // there every option is its name
        put("pull_action") { Prefs.floatingBar } // only the floating bar has the arrow
        put("bubble_system_settings") { Prefs.bubbleStyle == BubbleStyle.SYSTEM }
    }

    private fun custom(key: String) = LineTint.of(runSafely { Prefs.sp.getString(key, null) }.getOrNull()) == LineTint.CUSTOM

    /** The settings with such a rule. */
    val keys: Set<String> get() = RULES.keys

    /** Whether the row [key] shows with the current choices; a row without a rule always does. */
    fun shows(key: String?): Boolean = RULES[key]?.invoke() ?: true
}
