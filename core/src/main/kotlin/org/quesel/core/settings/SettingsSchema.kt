package org.quesel.core.settings

import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen

/** The type a setting stores; a value of another type is dropped on import. */
enum class SettingType { BOOLEAN, INT, STRING, STRING_SET }

/**
 * The type and value rules for settings files. Kept in core so an imported file is checked by
 * tested, pure code: unknown keys, wrong types, values a list does not offer and numbers outside
 * a slider's range are all skipped instead of reaching the app.
 */
object SettingsSchema {
    /** Per-trigger settings (`trig_<id>_<name>`), as [org.quesel.capture.Trigger] reads them. */
    private val TRIGGER_TYPES = mapOf(
        "enabled" to SettingType.BOOLEAN, "visible" to SettingType.BOOLEAN,
        "passthrough" to SettingType.BOOLEAN, "haptic" to SettingType.BOOLEAN,
        "length" to SettingType.INT, "thickness" to SettingType.INT, "offset" to SettingType.INT, "hold" to SettingType.INT,
        "edge" to SettingType.STRING, "gesture" to SettingType.STRING, "open" to SettingType.STRING, "mode" to SettingType.STRING,
    )

    /** The trigger sliders are built in code, so their ranges are not in any XML file. */
    private val TRIGGER_RANGES = mapOf(
        "length" to 10..100, "thickness" to 8..64, "offset" to -50..50, "hold" to 150..1500,
    )

    private val TRIGGER_VALUES = mapOf(
        "edge" to TriggerEdge.entries.mapTo(HashSet()) { it.wire },
        "gesture" to TriggerGesture.entries.mapTo(HashSet()) { it.wire },
        "open" to TriggerOpen.entries.mapTo(HashSet()) { it.wire },
        "mode" to CaptureMode.entries.mapTo(HashSet()) { it.pref },
    )

    fun triggerType(key: String): SettingType? =
        if (!key.startsWith("trig_")) null else TRIGGER_TYPES[key.substringAfterLast('_')]

    fun triggerRange(key: String): IntRange? =
        if (!key.startsWith("trig_")) null else TRIGGER_RANGES[key.substringAfterLast('_')]

    fun triggerValues(key: String): Set<String>? =
        if (!key.startsWith("trig_")) null else TRIGGER_VALUES[key.substringAfterLast('_')]

    fun typeOf(value: Any): SettingType? = when (value) {
        is Boolean -> SettingType.BOOLEAN
        is Int, is Long, is Double -> SettingType.INT
        is String -> SettingType.STRING
        is Set<*> -> SettingType.STRING_SET
        else -> null
    }

    /** A too-long or quoted name would change the header the multipart body is built from. */
    private val FORM_FIELD = Regex("[A-Za-z0-9_.\\-\\[\\]]{1,64}")

    /** Whether [value] is safe as a multipart form field name: no CR/LF, quotes, spaces or backslashes. */
    fun isSafeFormField(value: String): Boolean = FORM_FIELD.matches(value)

    /** The field name a custom upload uses: [value] when it is safe, otherwise the app's default. */
    fun formFieldName(value: String): String = value.takeIf { isSafeFormField(it) } ?: "image"

    /**
     * [values] limited to what the app can store: a known key ([types] or a trigger key), the
     * type the app uses for it, an offered choice for a list, a value inside the slider range.
     */
    fun validate(
        values: Map<String, Any>,
        types: Map<String, SettingType>,
        allowed: Map<String, Set<String>> = emptyMap(),
        ranges: Map<String, IntRange> = emptyMap(),
    ): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for ((key, raw) in values) {
            // Counters are rebuilt by the app, and secrets live in the Vault: neither travels
            // with a settings file, whatever type the local preferences happen to store.
            if (key.startsWith("stat_") || key.startsWith("blocklist_hosts_") || key.startsWith("secret_")) continue
            val value: Any = when (raw) {
                is Boolean, is String -> raw
                is Int, is Long, is Double -> (raw as Number).toInt()
                is Set<*> -> raw.map { it.toString() }.toSet()
                else -> continue
            }
            val want = types[key] ?: triggerType(key) ?: continue
            if (typeOf(value) != want) continue
            if (value is String) {
                val choices = allowed[key] ?: triggerValues(key)
                if (choices != null && value !in choices) continue
            }
            if (value is Int) {
                val range = ranges[key] ?: triggerRange(key)
                if (range != null && value !in range) continue
            }
            out[key] = value
        }
        return out
    }

    /** The target language to start with: the device's when it is offered, otherwise English. */
    fun defaultTargetLanguage(deviceLanguage: String, offered: Set<String>): String =
        deviceLanguage.takeIf { it in offered } ?: "en"

    /** A stored target language the offered list does not contain is replaced by the default. */
    fun repairTargetLanguage(stored: String?, offered: Set<String>, deviceLanguage: String): String =
        stored?.takeIf { it in offered } ?: defaultTargetLanguage(deviceLanguage, offered)
}
