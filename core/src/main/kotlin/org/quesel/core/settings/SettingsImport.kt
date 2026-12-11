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

    /** A backup file must not be able to bloat the endpoint list or its preference string. */
    private const val MAX_ENDPOINTS = 32
    /** A base URL can legitimately carry a long path; still bounded against preference bloat. */
    private const val MAX_URL = 2048
    private const val MAX_FIELD = 200
    private val ENDPOINT_ID = Regex("[A-Za-z0-9_-]{1,64}")
    /** The fields an endpoint entry has; anything else in a file is not stored back. */
    private val ENDPOINT_FIELDS = setOf("id", "url", "name", "model")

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

    /**
     * Endpoint JSON filtered to what the app can store: at most [MAX_ENDPOINTS] entries, an id of
     * the app's generated form and unique, an allowed URL within [MAX_URL], and name/model within
     * [MAX_FIELD].
     * Entries keep only id, url, name and model; any other field in the file (there is no endpoint
     * "kind") is dropped, so a backup cannot grow the preferences with unused metadata. Null when
     * the value is not an array.
     */
    fun endpoints(raw: String, isAllowedUrl: (String) -> Boolean): ImportedValue? {
        val list = try {
            MiniJson.parse(raw)
        } catch (e: IllegalArgumentException) {
            return null
        } as? List<*> ?: return null
        val kept = ArrayList<Map<String, Any>>()
        val ids = HashSet<String>()
        var dropped = false
        for (item in list) {
            // Later entries beyond the cap are dropped, not the first ones the user had.
            if (kept.size >= MAX_ENDPOINTS) { dropped = true; break }
            val entry = item as? Map<*, *>
            val id = entry?.get("id") as? String
            val url = (entry?.get("url") as? String)?.trim()
            val name = entry?.get("name")
            val model = entry?.get("model")
            val badText = (name != null && (name !is String || name.length > MAX_FIELD)) ||
                (model != null && (model !is String || model.length > MAX_FIELD))
            if (entry == null || id == null || !ENDPOINT_ID.matches(id) || id in ids ||
                url == null || url.length > MAX_URL || !isAllowedUrl(url) || badText) {
                dropped = true; continue
            }
            if (entry.keys.any { it !is String || it !in ENDPOINT_FIELDS }) dropped = true
            val clean = LinkedHashMap<String, Any>()
            clean["id"] = id
            clean["url"] = url
            (name as? String)?.trim()?.let { clean["name"] = it }
            (model as? String)?.trim()?.let { clean["model"] = it }
            ids += id
            kept += clean
        }
        return ImportedValue(kept, dropped)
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
