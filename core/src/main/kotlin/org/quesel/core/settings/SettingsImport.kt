package org.quesel.core.settings

import org.quesel.core.json.MiniJson

/** A value import may store, and whether part of the input was dropped as invalid. */
class ImportedValue(val value: Any, val dropped: Boolean)

/** The values an import may apply, and the keys whose value was dropped or trimmed. */
class ImportedSettings(val values: Map<String, Any>, val skipped: List<String>)

/**
 * The pure import checks that are more than a type or range: URL addresses, the endpoint list,
 * the blocklist URL lines and the multipart field name. [isAllowedUrl] is the caller's network
 * rule, so this module stays free of the app's network code.
 */
object SettingsImport {
    private val URL_KEYS = setOf("text_custom_url", "searx_url", "image_custom_url", "libre_url")

    /** One value after the string rules; null when it must not reach the app. */
    fun check(key: String, value: Any, isAllowedUrl: (String) -> Boolean): ImportedValue? {
        if (value !is String) return ImportedValue(value, false)
        return when (key) {
            in URL_KEYS -> value.takeIf {
                it.isBlank() || isAllowedUrl(if (key == "text_custom_url") it.replace("%s", "q") else it)
            }?.let { ImportedValue(it, false) }
            "ai_url" -> value.takeIf { it.isBlank() || isAllowedUrl(it) }?.let { ImportedValue(it, false) }
            "image_custom_field" -> value.takeIf(SettingsSchema::isSafeFormField)?.let { ImportedValue(it, false) }
            "ai_endpoints" -> endpoints(value, isAllowedUrl)
            "web_block_urls" -> lines(value, isAllowedUrl)
            else -> ImportedValue(value, false)
        }
    }

    /** Endpoint JSON filtered to entries with a non-blank id and an allowed URL; null when not an array. */
    fun endpoints(raw: String, isAllowedUrl: (String) -> Boolean): ImportedValue? {
        val list = try {
            MiniJson.parse(raw)
        } catch (e: IllegalArgumentException) {
            return null
        } as? List<*> ?: return null
        val kept = list.filterIsInstance<Map<*, *>>().filter { entry ->
            val id = entry["id"]
            val url = entry["url"]
            id is String && id.isNotBlank() && url is String && isAllowedUrl(url.trim())
        }
        return ImportedValue(kept, kept.size != list.size)
    }

    /** One URL per line; blank and #/! comment lines survive, every other line must pass [isAllowedUrl]. */
    fun lines(raw: String, isAllowedUrl: (String) -> Boolean): ImportedValue {
        val all = raw.lineSequence().map { it.trim() }.toList()
        val kept = all.filter { it.isEmpty() || it.startsWith("#") || it.startsWith("!") || isAllowedUrl(it) }
        return ImportedValue(kept.joinToString("\n"), kept.size != all.size)
    }

    /**
     * [values] checked by [SettingsSchema.validate] and then [check]. Keys that the app does not
     * import by design (secrets, traffic counters) are left out of [ImportedSettings.skipped];
     * every other dropped or trimmed key is listed there.
     */
    fun imported(
        values: Map<String, Any>,
        types: Map<String, SettingType>,
        allowed: Map<String, Set<String>>,
        ranges: Map<String, IntRange>,
        isAllowedUrl: (String) -> Boolean,
    ): ImportedSettings {
        val valid = SettingsSchema.validate(values, types, allowed, ranges)
        val kept = LinkedHashMap<String, Any>()
        val skipped = ArrayList<String>()
        for (key in values.keys) {
            if (key !in valid && !key.startsWith("secret_") && !key.startsWith("stat_") && !key.startsWith("blocklist_hosts_")) {
                skipped += key
            }
        }
        for ((key, value) in valid) {
            val checked = check(key, value, isAllowedUrl)
            if (checked == null) skipped += key
            else {
                kept[key] = checked.value
                if (checked.dropped) skipped += key
            }
        }
        return ImportedSettings(kept, skipped)
    }
}
