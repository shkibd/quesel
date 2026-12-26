package org.quesel.core.settings

/**
 * Which imported settings may be applied without the user's consent: only the ones that change
 * how the app looks or behaves on this device. Everything else (service addresses, engines,
 * network rules, start modes, the endpoint list, unknown keys) is sensitive, because a file
 * could otherwise point the stored API keys at its author's server.
 *
 * The set is explicit rather than built from name prefixes: a new sensitive key must never be
 * auto-imported just because its name starts like a harmless one. [SafePrefixesTest] keeps it
 * in step with the preferences the app really has.
 */
object SettingsSensitivity {
    /** Settings that are safe to import without asking; a key not listed here is sensitive. */
    val SAFE_KEYS: Set<String> = setOf(
        "action_order",
        "animations",
        "bubble_on", "bubble_opacity", "bubble_pos", "bubble_side", "bubble_size", "bubble_style", "bubble_system_settings",
        "capture_brightness", "capture_c1", "capture_c2", "capture_c3", "capture_cool", "capture_dim", "capture_filter",
        "capture_grain", "capture_long_direction", "capture_long_pace", "capture_note", "capture_palette", "capture_sepia",
        "capture_strength", "capture_tint", "capture_warm",
        "edge_hide_landscape",
        "haptics",
        "lasso_color", "lasso_custom", "lasso_glow", "lasso_trace", "lasso_width",
        "ocr_scripts", "ocr_speed",
        "option_style",
        "outline_color", "outline_custom", "outline_glow", "outline_time", "outline_width",
        "panel_at_start", "panel_style",
        "provider_icons", "provider_look", "provider_looks",
        "reading_anim", "results_height",
        "show_close", "show_modes", "show_settings",
        "theme_background", "theme_bg_custom", "theme_black", "theme_color", "theme_custom", "theme_mode",
        "triggers",
    )

    /**
     * Per-trigger fields that only shape the on-device strip. `mode` decides what opens after the
     * gesture and so is sensitive; a field this build does not know is sensitive too.
     */
    private val SAFE_TRIGGER_FIELDS = setOf(
        "enabled", "edge", "gesture", "length", "thickness", "offset", "hold",
        "visible", "passthrough", "haptic", "open",
    )

    /** Whether importing [key] needs the user's consent because it changes where data goes. */
    fun isSensitive(key: String): Boolean {
        if (key.startsWith("trig_")) return key.substringAfterLast('_') !in SAFE_TRIGGER_FIELDS
        return key !in SAFE_KEYS
    }
}
