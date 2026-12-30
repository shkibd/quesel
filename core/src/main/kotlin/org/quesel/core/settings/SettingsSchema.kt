package org.quesel.core.settings

import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen
import kotlin.math.floor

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

    /**
     * Settings the app writes only from code, with no settings-page element whose type an import
     * could read. Without this table a file restored onto a fresh install is checked against the
     * destination's current values, which are empty then, so the value is dropped. `source_online`
     * (the overlay's On device / Online switch) travels too; it decides where data goes, so
     * [SettingsSensitivity] asks before applying it. The single search addresses of older versions
     * (`searx_url` and the like) are here for their files: the app turns them into added services.
     */
    val CODE_TYPES: Map<String, SettingType> = mapOf(
        "accel" to SettingType.STRING,
        "ai_endpoints" to SettingType.STRING,
        "ai_model" to SettingType.STRING,
        "ai_url" to SettingType.STRING,
        "bubble_pos" to SettingType.INT,
        "bubble_side" to SettingType.STRING,
        "chat_site" to SettingType.STRING,
        "edge_excluded" to SettingType.STRING,
        "idle_unload" to SettingType.INT,
        "image_custom_field" to SettingType.STRING,
        "image_custom_url" to SettingType.STRING,
        "image_engine" to SettingType.STRING,
        "image_hidden" to SettingType.STRING,
        "image_order" to SettingType.STRING,
        "ocr_engine" to SettingType.STRING,
        "ocr_parts" to SettingType.STRING_SET,
        "ocr_scripts" to SettingType.STRING_SET,
        "ocr_speed" to SettingType.STRING,
        "own_searches" to SettingType.STRING,
        "provider_icons" to SettingType.STRING,
        "provider_looks" to SettingType.STRING,
        "searx_url" to SettingType.STRING,
        "source_online" to SettingType.BOOLEAN,
        "text_custom_url" to SettingType.STRING,
        "text_engine" to SettingType.STRING,
        "text_hidden" to SettingType.STRING,
        "text_in_app" to SettingType.BOOLEAN,
        "text_order" to SettingType.STRING,
        "threads" to SettingType.STRING,
        "triggers" to SettingType.STRING,
        "web_block_urls" to SettingType.STRING,
    )

    /** The choices and ranges of the code-built controls, as their listeners build them. */
    val CODE_VALUES: Map<String, Set<String>> = mapOf(
        "accel" to Accel.entries.mapTo(HashSet()) { it.wire },
        "bubble_side" to setOf("left", "right"),
        // The old name in a settings file is accepted; Prefs.migrate() renames it after the import.
        "ocr_engine" to OcrEngine.entries.mapTo(hashSetOf(OcrEngine.OLD_QUESEL_OCR)) { it.wire },
        "ocr_speed" to OcrSpeed.entries.mapTo(HashSet()) { it.wire },
        "threads" to setOf("0", "1", "2", "4"),
    )

    val CODE_RANGES: Map<String, IntRange> = mapOf("bubble_pos" to 0..100, "idle_unload" to 5..600)

    /** The Int bounds as Long, so a JSON long is compared before it is narrowed. */
    private val INT_RANGE = Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()

    /** [value] as an Int only when it is finite, has no fraction and fits Int. */
    private fun intValue(value: Double): Int? {
        if (!value.isFinite() || value != floor(value)) return null
        if (value < Int.MIN_VALUE.toDouble() || value > Int.MAX_VALUE.toDouble()) return null
        return value.toInt()
    }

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

    /** Keys that never travel with a settings file, in either direction. */
    fun isLocalOnly(key: String) = key.startsWith("stat_") || key.startsWith("blocklist_hosts_") ||
        key.startsWith("secret_") || key.startsWith("api_keys_")

    /**
     * [values] limited to what the app can store: a known key (a page's [types] map, a
     * [CODE_TYPES] key or a trigger key), the type the app uses for it, an offered choice for a
     * list, a value inside the slider range.
     */
    fun validate(
        values: Map<String, Any>,
        types: Map<String, SettingType>,
        allowed: Map<String, Set<String>> = emptyMap(),
        ranges: Map<String, IntRange> = emptyMap(),
    ): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for ((key, raw) in values) {
            // Counters are rebuilt by the app, secrets live in the Vault and the key migration's
            // state ("api_keys_") belongs to this install: none travels with a settings file.
            if (isLocalOnly(key)) continue
            // JSON numbers arrive as Int, Long or Double. Check them before narrowing: toInt()
            // wraps a long value (4294967326 becomes 30) and truncates a fraction (400.9 becomes
            // 400), so a later range check would let both through.
            val value: Any = when (raw) {
                is Boolean, is String -> raw
                is Int -> raw
                is Long -> raw.takeIf { it in INT_RANGE }?.toInt() ?: continue
                is Double -> intValue(raw) ?: continue
                is Set<*> -> raw.map { it.toString() }.toSet()
                else -> continue
            }
            // The table is the declared type of a code-written setting; a page's map covers the
            // rest of the persistent keys, and triggers are the last declared group.
            val want = CODE_TYPES[key] ?: types[key] ?: triggerType(key) ?: continue
            if (typeOf(value) != want) continue
            if (value is String) {
                val choices = CODE_VALUES[key] ?: allowed[key] ?: triggerValues(key)
                if (choices != null && value !in choices) continue
            }
            if (value is Int) {
                val range = CODE_RANGES[key] ?: ranges[key] ?: triggerRange(key)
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
