package org.quesel.core.settings

import org.quesel.core.json.MiniJson
import org.quesel.core.net.OwnSearch

/** A value import may store, and whether part of the input was dropped as invalid. */
class ImportedValue(val value: Any, val dropped: Boolean)

/** The values an import may apply, and the keys whose value was dropped or trimmed. */
class ImportedSettings(val values: Map<String, Any>, val skipped: List<String>)

/** How a settings file is used: a preview changes nothing, an apply may include the sensitive part. */
enum class ImportPass { PREVIEW, APPLY_SAFE, APPLY_ALL }

/** One preference value a staged [SettingsImport.plan] writes: a Boolean, Int, String or Set<*>. */
class ImportWrite(val key: String, val value: Any)

/**
 * The preference writes an import stages before the app touches the preferences. Sensitive keys
 * are left out unless the user chose to apply them; [removeAfterSelect] is the separate decision
 * about the stored after-selection choice, and [applied] is the count the user is told.
 */
class ImportPlan(val writes: List<ImportWrite>, val removeAfterSelect: Boolean) {
    val applied: Int get() = writes.size
}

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
    /**
     * `web_block_urls` is a short list of list URLs, not a data file: 200 lines and 64 KiB are far
     * above real use (a downloaded preset is fetched separately and never stored here) and keep
     * one import from bloating the preference and every later blocklist build. Over a cap the
     * whole value is refused, never truncated, so the user sees it was skipped.
     */
    private const val MAX_BLOCK_URL_LINES = 200
    private const val MAX_BLOCK_URL_CHARS = 64 * 1024
    /**
     * `web_block_extra` holds pasted host rules, which can be a whole hosts file. The settings
     * editor can already store such a list, so a user's own export must import again: 20,000
     * lines and 512 KiB (524,288 chars) are above a realistic hosts file and still bound the
     * preference and the blocklist build.
     */
    private const val MAX_EXTRA_LINES = 20_000
    private const val MAX_EXTRA_CHARS = 512 * 1024
    private val ENDPOINT_ID = Regex("[A-Za-z0-9_-]{1,64}")
    /** The fields an endpoint entry has; anything else in a file is not stored back. */
    private val ENDPOINT_FIELDS = setOf("id", "url", "name", "model")
    /**
     * An Android package name: at least two dot-separated segments, each starting with a letter.
     * The service compares the foreground package to these exact names, so a token that cannot
     * be one names nothing and is refused instead of being stored where it matches no app.
     */
    private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    /** Whether [raw] is the exclusion list the app stores: package names split by comma, space or newline. */
    fun isPackageList(raw: String): Boolean =
        raw.split(',', ' ', '\n', '\r', '\t').all { it.isBlank() || PACKAGE_NAME.matches(it.trim()) }

    /** One value after the string rules; null when it must not reach the app. */
    fun check(key: String, value: Any, isAllowedUrl: (String) -> Boolean): ImportedValue? {
        if (value !is String) return ImportedValue(value, false)
        return when (key) {
            // The query placeholder must stay in the path/query/fragment: the address around it
            // decides which server receives a selection.
            "text_custom_url" -> value.takeIf {
                it.isBlank() || (isCustomSearchTemplate(it) && isAllowedUrl(it.replace("%s", "q")))
            }?.let { ImportedValue(it, false) }
            in URL_KEYS -> value.takeIf { it.isBlank() || isAllowedUrl(it) }?.let { ImportedValue(it, false) }
            "ai_url" -> value.takeIf { it.isBlank() || isAllowedUrl(it) }?.let { ImportedValue(it, false) }
            "edge_excluded" -> value.takeIf(::isPackageList)?.let { ImportedValue(it, false) }
            "image_custom_field" -> value.takeIf(SettingsSchema::isSafeFormField)?.let { ImportedValue(it, false) }
            "ai_endpoints" -> endpoints(value, isAllowedUrl)
            "own_searches" -> OwnSearch.parse(value, isAllowedUrl)?.let { (list, dropped) -> ImportedValue(list, dropped) }
            "text_engine", "image_engine" -> value.takeIf(OwnSearch::isId)?.let { ImportedValue(it, false) }
            "web_block_urls" -> lines(value, isAllowedUrl)
            // Host rules (plain hosts, hosts-file lines, `||host^`): BlocklistParser owns their
            // format, so only the size is checked here.
            "web_block_extra" -> if (withinExtraCaps(value)) ImportedValue(value, false) else null
            else -> ImportedValue(value, false)
        }
    }

    /**
     * Whether [template] has exactly one `%s` and it sits after the authority: in the path,
     * query or fragment. In the scheme, user info, host or port it would let a file change which
     * server a selection is sent to while the rest of the app still looks like a search URL.
     */
    fun isCustomSearchTemplate(template: String): Boolean {
        val at = template.indexOf("%s")
        if (at < 0 || template.indexOf("%s", at + 2) >= 0) return false
        val scheme = template.indexOf("://")
        if (scheme < 0) return false
        val authorityEnd = template.indexOfAny(charArrayOf('/', '?', '#'), scheme + 3)
        return authorityEnd in 0 until at
    }

    /**
     * Whether applying a file must remove the stored `after_select` so the app's migration can
     * rebuild it from the legacy `auto_image_search`/`auto_ocr_selection` pair. That pair is
     * sensitive, so only an apply that includes it may replace the user's choice: a "Skip these"
     * import must keep the current after-selection setting.
     */
    fun dropsStoredAfterSelect(pass: ImportPass, fileHasAfterSelect: Boolean, legacyKeysImported: Boolean): Boolean =
        pass == ImportPass.APPLY_ALL && !fileHasAfterSelect && legacyKeysImported

    /**
     * Stages [values] for an apply: the writes a [withSensitive] import makes, in file order, and
     * whether the stored `after_select` must go before the app's migration rebuilds it from the
     * legacy pair. Nothing here touches a preference, so the app can build one editor and treat a
     * failure after the write as a partial import rather than a failed one.
     */
    fun plan(values: Map<String, Any>, withSensitive: Boolean, fileHasAfterSelect: Boolean): ImportPlan {
        val writes = values.entries
            .filter { withSensitive || !SettingsSensitivity.isSensitive(it.key) }
            .map { ImportWrite(it.key, it.value) }
        val legacyImported = values.keys.any { it == "auto_image_search" || it == "auto_ocr_selection" }
        val pass = if (withSensitive) ImportPass.APPLY_ALL else ImportPass.APPLY_SAFE
        return ImportPlan(writes, dropsStoredAfterSelect(pass, fileHasAfterSelect, legacyImported))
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

    /**
     * One URL per line; blank and #/! comment lines survive, every other line must pass
     * [isAllowedUrl]. Null when the value is over [MAX_BLOCK_URL_LINES] or [MAX_BLOCK_URL_CHARS].
     */
    fun lines(raw: String, isAllowedUrl: (String) -> Boolean): ImportedValue? {
        if (!withinCaps(raw, MAX_BLOCK_URL_LINES, MAX_BLOCK_URL_CHARS)) return null
        val all = raw.lineSequence().map { it.trim() }.toList()
        val kept = all.filter { it.isEmpty() || it.startsWith("#") || it.startsWith("!") || isAllowedUrl(it) }
        return ImportedValue(kept.joinToString("\n"), kept.size != all.size)
    }

    private fun withinExtraCaps(raw: String): Boolean = withinCaps(raw, MAX_EXTRA_LINES, MAX_EXTRA_CHARS)

    private fun withinCaps(raw: String, maxLines: Int, maxChars: Int): Boolean =
        raw.length <= maxChars && raw.lineSequence().count() <= maxLines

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
            if (key !in valid && !SettingsSchema.isLocalOnly(key)) {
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
