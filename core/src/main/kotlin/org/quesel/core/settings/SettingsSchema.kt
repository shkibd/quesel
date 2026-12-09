package org.quesel.core.settings

/**
 * The type and value rules for settings files. Kept in core so an imported file is checked by
 * tested, pure code: unknown keys, wrong types, values a list does not offer and numbers outside
 * a slider's range are all skipped instead of reaching the app.
 */
object SettingsSchema {
    /** Per-trigger settings (`trig_<id>_<name>`), as [org.quesel.capture.Trigger] reads them. */
    private val TRIGGER_TYPES = mapOf(
        "enabled" to 'b', "visible" to 'b', "passthrough" to 'b', "haptic" to 'b',
        "length" to 'i', "thickness" to 'i', "offset" to 'i', "hold" to 'i',
        "edge" to 's', "gesture" to 's', "open" to 's', "mode" to 's',
    )

    /** The trigger sliders are built in code, so their ranges are not in any XML file. */
    private val TRIGGER_RANGES = mapOf(
        "length" to 10..100, "thickness" to 8..64, "offset" to -50..50, "hold" to 150..1500,
    )

    private val TRIGGER_VALUES = mapOf(
        "edge" to setOf("bottom", "top", "left", "right"),
        "gesture" to setOf("hold", "double", "swipe"),
        "open" to setOf("hold", "release"),
        "mode" to setOf("default", "select", "text", "translate"),
    )

    fun triggerType(key: String): Char? =
        if (!key.startsWith("trig_")) null else TRIGGER_TYPES[key.substringAfterLast('_')]

    fun triggerRange(key: String): IntRange? =
        if (!key.startsWith("trig_")) null else TRIGGER_RANGES[key.substringAfterLast('_')]

    fun triggerValues(key: String): Set<String>? =
        if (!key.startsWith("trig_")) null else TRIGGER_VALUES[key.substringAfterLast('_')]

    fun typeOf(value: Any): Char? = when (value) {
        is Boolean -> 'b'
        is Int, is Long, is Double -> 'i'
        is String -> 's'
        is Set<*> -> 'S'
        else -> null
    }

    /**
     * [values] limited to what the app can store: a known key ([types] or a trigger key), the
     * type the app uses for it, an offered choice for a list, a value inside the slider range.
     */
    fun validate(
        values: Map<String, Any>,
        types: Map<String, Char>,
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
