package org.quesel

import org.json.JSONObject
import org.quesel.core.settings.Accel
import org.quesel.core.settings.ImportPass
import org.quesel.core.settings.OcrSpeed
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
    /** Older exports chose what happens after a selection with these two switches. */
    private const val LEGACY_AUTO_IMAGE = "auto_image_search"
    private const val LEGACY_AUTO_OCR = "auto_ocr_selection"

    /** Export everything except secrets (Vault), traffic counters and cached host counts. */
    fun exportJson(): String {
        val o = org.json.JSONObject()
        for ((k, v) in Prefs.sp.all) {
            if (k.startsWith("secret_") || k.startsWith("stat_") || k.startsWith("blocklist_hosts_")) continue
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
    }

    private fun sensitive(k: String) = SettingsSensitivity.isSensitive(k)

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
        // A value the app already stores for the key wins: it knows the real type even when the
        // key is not on any screen any more.
        val storedTypes = HashMap(schema.types)
        for ((k, v) in Prefs.sp.all) {
            // Secrets and the counters/cached host counts never import; the schema drops them too.
            if (k.startsWith("secret_") || k.startsWith("stat_") || k.startsWith("blocklist_hosts_")) continue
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
        val types = HashMap<String, SettingType>(mapOf("ocr_scripts" to SettingType.STRING_SET, org.quesel.capture.Triggers.KEY to SettingType.STRING,
            "ocr_speed" to SettingType.STRING, "accel" to SettingType.STRING, "threads" to SettingType.STRING,
            "idle_unload" to SettingType.INT, "ai_endpoints" to SettingType.STRING,
            "ai_url" to SettingType.STRING, "ai_model" to SettingType.STRING, "chat_site" to SettingType.STRING))
        val allowed = HashMap<String, Set<String>>(mapOf(
            // Settings the models page builds in code.
            "ocr_speed" to OcrSpeed.entries.mapTo(HashSet()) { it.wire }, "accel" to Accel.entries.mapTo(HashSet()) { it.wire },
            "threads" to setOf("0", "1", "2", "4")))
        val ranges = HashMap<String, IntRange>(mapOf("idle_unload" to 5..600))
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
     */
    fun importJson(parsed: Parsed, withSensitive: Boolean): ImportResult {
        val imported = parsed.imported
        val endpointsBefore = AiEndpoints.all
        val libreBefore = Prefs.libreUrl
        val e = Prefs.sp.edit()
        var n = 0
        for ((k, v) in imported.values) {
            if (sensitive(k) && !withSensitive) continue
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toSet())
            }
            n++
        }
        // The legacy pair is sensitive, and the migration only helps when both reach the app:
        // dropping after_select for a "Skip these" import would silently reset the user's choice.
        val legacyImported = imported.values.keys.any { it == LEGACY_AUTO_IMAGE || it == LEGACY_AUTO_OCR }
        val pass = if (withSensitive) ImportPass.APPLY_ALL else ImportPass.APPLY_SAFE
        if (SettingsImport.dropsStoredAfterSelect(pass, parsed.fileHasAfterSelect, legacyImported)) e.remove("after_select")
        e.apply()
        Prefs.migrate()
        AiEndpoints.dropMovedKeys(endpointsBefore)
        // The LibreTranslate key belongs to its server: a file that moves the URL drops it.
        if (Prefs.libreUrl != libreBefore && !AiEndpoints.sameServer(libreBefore, Prefs.libreUrl)) Vault.put(App.instance, "libre_key", null)
        // A sensitive value was not applied anyway when the user declined that part of the file.
        return ImportResult(n, imported.skipped.filter { withSensitive || !sensitive(it) })
    }

    /** What [importJson] applied, and the keys whose value was dropped or trimmed as invalid. */
    class ImportResult(val applied: Int, val skipped: List<String>)
}
