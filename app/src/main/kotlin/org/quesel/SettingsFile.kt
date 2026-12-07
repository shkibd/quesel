package org.quesel

import org.json.JSONObject

/**
 * Importing a settings file written by [Prefs.exportJson]. A file can come from anywhere, so
 * only known keys with the type the app stores are applied, and the settings that decide where
 * data goes need the user's explicit consent.
 */
object SettingsFile {
    /**
     * Settings that decide where data is sent or when it leaves the phone. An imported file could
     * point them at someone else's server (the stored API keys would then go there), so import
     * applies them only after the user has seen and accepted them ([importChanges]).
     */
    private val SENSITIVE = setOf("text_engine", "text_custom_url", "searx_url", "image_engine", "image_custom_url",
        "translate_engine", "libre_url", "ai_url", "ai_model", "offline", "after_select", "source_online", "web_block_urls")
    private fun sensitive(k: String) = k in SENSITIVE || k.startsWith("net_")

    /** The settings file's values, checked: only known keys with the type the app stores for them. */
    private fun importValues(raw: String): Map<String, Any> {
        val root = JSONObject(raw)
        require(root.optInt("quesel_settings") == 1) { "Not a Quesel settings file" }
        val o = root.getJSONObject("values")
        val out = LinkedHashMap<String, Any>()
        for (k in o.keys()) {
            if (k.startsWith("stat_")) continue
            val v: Any = when (val x = o.get(k)) {
                is Boolean, is String -> x
                is Int, is Long, is Double -> (x as Number).toInt()
                is org.json.JSONArray -> (0 until x.length()).map { x.getString(it) }.toSet()
                else -> continue
            }
            val want = Prefs.sp.all[k]?.let { typeOf(it) } ?: knownTypes[k] ?: triggerType(k) ?: continue
            if (typeOf(v) == want) out[k] = v
        }
        return out
    }

    private fun typeOf(v: Any) = when (v) { is Boolean -> 'b'; is Int, is Long -> 'i'; is String -> 's'; is Set<*> -> 'S'; else -> '?' }

    /** Value types of the settings screens' keys, read from their XML. */
    private val knownTypes: Map<String, Char> by lazy {
        val out = HashMap<String, Char>(mapOf("ocr_scripts" to 'S', org.quesel.capture.Triggers.KEY to 's'))
        val ns = "http://schemas.android.com/apk/res-auto"
        val res = App.instance.resources
        for (name in listOf("settings_root", "pref_activation", "pref_ai", "pref_appearance", "pref_backup", "pref_history",
            "pref_network", "pref_overlay", "pref_search", "pref_translation")) {
            val id = res.getIdentifier(name, "xml", App.instance.packageName).takeIf { it != 0 } ?: continue
            val p = res.getXml(id)
            try {
                while (p.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (p.eventType != org.xmlpull.v1.XmlPullParser.START_TAG) continue
                    val key = p.getAttributeValue(ns, "key") ?: continue
                    out[key] = when {
                        p.name.endsWith("SwitchPreferenceCompat") -> 'b'
                        p.name.endsWith("SliderPreference") -> 'i'
                        p.name.endsWith("ListPreference") || p.name.endsWith("EditTextPreference") -> 's'
                        else -> continue
                    }
                }
            } finally { p.close() }
        }
        out
    }

    /** Per-trigger settings (`trig_<id>_<name>`), as [org.quesel.capture.Trigger] reads them. */
    private fun triggerType(k: String): Char? {
        if (!k.startsWith("trig_")) return null
        return when (k.substringAfterLast('_')) {
            "enabled", "visible", "passthrough", "haptic" -> 'b'
            "length", "thickness", "offset", "hold" -> 'i'
            "edge", "gesture", "open", "mode" -> 's'
            else -> null
        }
    }

    /** What importing [raw] would change in the settings that decide where data goes, as key to new value. */
    fun importChanges(raw: String): Map<String, String> =
        importValues(raw).filter { (k, v) -> sensitive(k) && Prefs.sp.all[k] != v }.mapValues { it.value.toString() }

    /**
     * Applies a settings file; the settings in [importChanges] only when [withSensitive]. Unknown
     * keys and values of the wrong type are skipped, so a file cannot break the app.
     */
    fun importJson(raw: String, withSensitive: Boolean): Int {
        val values = importValues(raw)
        val e = Prefs.sp.edit()
        var n = 0
        for ((k, v) in values) {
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
        return n
    }
}
