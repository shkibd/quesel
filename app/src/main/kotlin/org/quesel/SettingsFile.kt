package org.quesel

import org.json.JSONObject
import org.quesel.core.settings.Accel
import org.quesel.core.settings.OcrSpeed
import org.quesel.core.settings.ImportedSettings
import org.quesel.core.settings.SettingType
import org.quesel.core.settings.SettingsImport
import org.quesel.core.settings.SettingsSchema
import org.quesel.net.Net

/**
 * Importing a settings file written by [exportJson]. A file can come from anywhere, so
 * only known keys with the type the app stores are applied, and the settings that decide where
 * data goes need the user's explicit consent. The pure checking lives in [SettingsSchema].
 */
object SettingsFile {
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
     * Settings that decide where data goes: a file could point them at someone else's server (the
     * stored keys would then go there), so import applies them only after the user accepted them.
     */
    private val SAFE_PREFIXES = listOf("theme_", "capture_", "anim", "haptic", "reading_anim", "option_style", "panel_",
        "results_height", "close_button", "show_modes", "hide_landscape", "ocr_scripts", "ocr_speed",
        "bubble_", "show_settings", "page_theme", "action_order")
    private val SAFE_TRIGGER = setOf("enabled", "edge", "gesture", "length", "thickness", "offset", "hold", "visible",
        "passthrough", "haptic", "open")

    /**
     * Everything except appearance, layout and on-device recognition choices counts: service URLs,
     * engines, network rules, start modes, tracker and cookie settings, and unknown keys.
     */
    private fun sensitive(k: String): Boolean {
        if (k.startsWith("trig_")) return k.substringAfterLast('_') !in SAFE_TRIGGER
        if (k == org.quesel.capture.Triggers.KEY) return false
        return SAFE_PREFIXES.none { k.startsWith(it) }
    }

    /** The settings file's values, checked: only known keys with the type the app stores for them. */
    private fun importValues(raw: String): ImportedSettings {
        val root = JSONObject(raw)
        require(root.optInt("quesel_settings") == 1) { App.instance.getString(R.string.set_not_settings_file) }
        val o = root.getJSONObject("values")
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
            if (k.startsWith("secret_")) continue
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

    /** What importing [raw] would change in the settings that decide where data goes, as key to new value. */
    fun importChanges(raw: String): Map<String, String> =
        importValues(raw).values.filter { (k, v) -> sensitive(k) && Prefs.sp.all[k] != v }.mapValues { it.value.toString() }

    /**
     * Applies a settings file; the settings in [importChanges] only when [withSensitive]. Unknown
     * keys, values of the wrong type and addresses the network rules reject are skipped, so a
     * file cannot break the app; [ImportResult.skipped] names them.
     */
    fun importJson(raw: String, withSensitive: Boolean): ImportResult {
        val imported = importValues(raw)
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
        val o = JSONObject(raw).getJSONObject("values")
        if (!o.has("after_select") && (o.has("auto_image_search") || o.has("auto_ocr_selection"))) e.remove("after_select")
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
