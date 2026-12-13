package org.quesel

import org.json.JSONObject
import org.quesel.core.settings.ImportedSettings
import org.quesel.core.settings.SettingType
import org.quesel.core.settings.SettingsImport
import org.quesel.core.settings.SettingsSchema
import org.quesel.core.settings.SettingsSensitivity
import org.quesel.net.Net

/**
 * Importing a settings file written by [exportJson]. A file can come from anywhere, so
 * only known keys with the type the app stores are applied, and the settings that decide where
 * data goes need the user's explicit consent. The pure checking lives in [SettingsSchema] and
 * [SettingsImport].
 */
object SettingsFile {
    /** Export everything except secrets (Vault), traffic counters, cached host counts and the key migration's state. */
    fun exportJson(): String {
        val o = org.json.JSONObject()
        for ((k, v) in Prefs.sp.all) {
            if (org.quesel.core.settings.SettingsSchema.isLocalOnly(k)) continue
            o.put(k, if (v is Set<*>) org.json.JSONArray(v.toList()) else v)
        }
        return org.json.JSONObject().put("quesel_settings", 1).put("values", o).toString(2)
    }

    /**
     * A settings file parsed and checked once: the confirmation preview and the apply both read
     * this model, so a file is not parsed or validated again after the user answers.
     */
    class Parsed internal constructor(
        internal val imported: ImportedSettings,
        internal val fileHasAfterSelect: Boolean,
    ) {
        /** What importing would change in the settings that decide where data goes, as key to new value. */
        val changes: Map<String, String> = imported.values
            .filter { (k, v) -> SettingsSensitivity.isSensitive(k) && Prefs.sp.all[k] != v }
            .mapValues { it.value.toString() }

        /** The keys whose value in the file is invalid and will not be imported. */
        val skipped: List<String> get() = imported.skipped
    }

    /** Parses and checks [raw] once; throws [IllegalArgumentException] when it is not a settings file. */
    fun parse(raw: String): Parsed {
        val root = JSONObject(raw)
        require(root.optInt("quesel_settings") == 1) { App.instance.getString(R.string.set_not_settings_file) }
        val values = root.getJSONObject("values")
        return Parsed(importValues(values), values.has("after_select"))
    }

    /** The settings file's values, checked: only known keys with the type the app stores for them. */
    private fun importValues(o: JSONObject): ImportedSettings {
        val values = LinkedHashMap<String, Any>()
        for (k in o.keys()) {
            values[k] = when (val x = o.get(k)) {
                is org.json.JSONArray -> (0 until x.length()).map { x.getString(it) }.toSet()
                else -> x
            }
        }
        // A stored value can name the type of a key this build no longer declares on a page and
        // does not list in the central table. It never replaces a declared type, so a stale or
        // corrupt stored value cannot widen what a file may import.
        val storedTypes = HashMap(schema.types)
        for ((k, v) in Prefs.sp.all) {
            // Secrets and the counters/cached host counts never import; the schema drops them too.
            if (k.startsWith("secret_") || k.startsWith("stat_") || k.startsWith("blocklist_hosts_")) continue
            if (k in storedTypes || k in SettingsSchema.CODE_TYPES) continue
            v?.let(SettingsSchema::typeOf)?.let { storedTypes[k] = it }
        }
        val checked = SettingsImport.imported(values, storedTypes, schema.allowed, schema.ranges) { Net.isAllowedUrl(it) }
        val out = LinkedHashMap<String, Any>()
        for ((k, v) in checked.values) out[k] = if (k == "ai_endpoints" && v is List<*>) AiEndpoints.toJson(v) else v
        return ImportedSettings(out, checked.skipped)
    }

    /** One immutable view of the XML pages: types, list choices and slider ranges, read once. */
    private class PrefSchema(val types: Map<String, SettingType>, val allowed: Map<String, Set<String>>, val ranges: Map<String, IntRange>)
    private val schema: PrefSchema by lazy {
        // A page declares the keys it builds in its XML; settings written only from code get
        // their type, choices and range from SettingsSchema's central table.
        val types = HashMap<String, SettingType>()
        val allowed = HashMap<String, Set<String>>()
        val ranges = HashMap<String, IntRange>()
        val ns = "http://schemas.android.com/apk/res-auto"
        val res = App.instance.resources
        for (page in org.quesel.ui.SettingsPage.entries) {
            val p = res.getXml(page.xml)
            try {
                while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (p.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                    val key = p.getAttributeValue(ns, "key") ?: continue
                    // Secrets are never imported or exported; the schema also drops them.
                    if (key.startsWith("secret_")) continue
                    if (p.name.endsWith("ListPreference")) {
                        val values = p.getAttributeResourceValue(ns, "entryValues", 0)
                        if (values != 0) allowed[key] = res.getStringArray(values).toSet()
                    }
                    if (p.name.endsWith("SliderPreference")) {
                        val lo = p.getAttributeIntValue(ns, "sliderMin", Int.MIN_VALUE); val hi = p.getAttributeIntValue(ns, "sliderMax", Int.MAX_VALUE)
                        ranges[key] = lo..hi
                    }
                    types[key] = when {
                        p.name.endsWith("SwitchPreferenceCompat") -> SettingType.BOOLEAN
                        p.name.endsWith("SliderPreference") -> SettingType.INT
                        p.name.endsWith("ListPreference") || p.name.endsWith("EditTextPreference") -> SettingType.STRING
                        // Reorderable lists: one comma-separated string, edited by dragging.
                        p.name.endsWith("OrderPreference") -> SettingType.STRING
                        else -> continue
                    }
                }
            } finally { p.close() }
        }
        PrefSchema(types, allowed, ranges)
    }

    /**
     * Applies [parsed]; the settings in [Parsed.changes] only when [withSensitive]. Unknown keys,
     * values of the wrong type and addresses the network rules reject are skipped, so a file
     * cannot break the app; [ImportResult.skipped] names them.
     *
     * The preference writes are staged before the one editor is applied: from that point on a
     * failing cleanup (migration, retiring endpoint keys) is reported as [ImportResult.partial],
     * never as a failed import, because the preferences have already changed. Each cleanup step is
     * idempotent and is retried once.
     */
    fun importJson(parsed: Parsed, withSensitive: Boolean): ImportResult {
        val imported = parsed.imported
        val plan = SettingsImport.plan(imported.values, withSensitive, parsed.fileHasAfterSelect)
        val endpointsBefore = AiEndpoints.all
        val libreBefore = Prefs.libreUrl
        val e = Prefs.sp.edit()
        for (write in plan.writes) when (val v = write.value) {
            is Boolean -> e.putBoolean(write.key, v)
            is Int -> e.putInt(write.key, v)
            is String -> e.putString(write.key, v)
            is Set<*> -> e.putStringSet(write.key, v.map { it.toString() }.toSet())
        }
        if (plan.removeAfterSelect) e.remove("after_select")
        e.apply()
        val failures = ArrayList<String>()
        cleanup("migration", failures) { Prefs.migrate() }
        cleanup("endpoint keys", failures) { AiEndpoints.dropMovedKeys(endpointsBefore) }
        // The LibreTranslate key belongs to its server: a file that moves the URL drops it.
        if (Prefs.libreUrl != libreBefore && !AiEndpoints.sameServer(libreBefore, Prefs.libreUrl)) {
            cleanup("LibreTranslate key", failures) { Vault.put(App.instance, "libre_key", null) }
        }
        // A rejected value is named whatever the user chose for the sensitive settings: the file
        // could not supply it, so dropping it silently would hide a bad or partial export.
        return ImportResult(plan.applied, imported.skipped, failures)
    }

    /** Runs one idempotent cleanup step, retrying once; [failures] gets the step's name if it stays failed. */
    private fun cleanup(name: String, failures: MutableList<String>, step: () -> Unit) {
        if (runSafely(step).isSuccess) return
        if (runSafely(step).isFailure) failures += name
    }

    /** What [importJson] applied, and the keys whose value was dropped or trimmed as invalid. */
    class ImportResult(val applied: Int, val skipped: List<String>, val failedCleanup: List<String>) {
        /** Preferences were applied but a cleanup step could not finish: report it as partial. */
        val partial: Boolean get() = failedCleanup.isNotEmpty()
    }
}
