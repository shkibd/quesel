package org.quesel

import org.json.JSONArray
import org.json.JSONObject
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.OwnSearch
import org.quesel.core.net.OwnSearchKind
import org.quesel.core.net.TextEngine
import org.quesel.core.settings.SettingsSchema

/** The search services the user added ([OwnSearch]), web and picture search together in one setting. */
object OwnSearches {
    private const val KEY = "own_searches"
    /** The settings of older versions, which had room for one of each kind. */
    private val LEGACY = listOf("searx_url", "text_in_app", "text_custom_url", "image_custom_url", "image_custom_field")

    private class Read(val raw: String, val list: List<OwnSearch>)

    // Asked for every request of a result page: parsed again only when the setting changed.
    @Volatile private var read = Read("", emptyList())

    val all: List<OwnSearch> get() {
        val raw = runSafely { Prefs.sp.getString(KEY, null) }.getOrNull().orEmpty() // a value of another type reads as no list
        read.let { if (it.raw == raw) return it.list }
        // What may be loaded is checked with every request; here only the form counts.
        val list = if (raw.isEmpty()) emptyList() else OwnSearch.parse(raw) { true }?.first.orEmpty()
        read = Read(raw, list)
        return list
    }

    /** Every address, for the network code: these servers may also be on the user's own network. */
    val addresses: List<String> get() = all.map { it.url }

    fun get(image: Boolean, id: String): OwnSearch? = all.firstOrNull { it.image == image && it.id == id }

    fun newId(): String = OwnSearch.NEW_ID + java.util.UUID.randomUUID().toString().replace("-", "").take(12)

    /** Adds [service], or replaces the one with its id. */
    fun save(service: OwnSearch) {
        val list = all.toMutableList()
        val at = list.indexOfFirst { it.image == service.image && it.id == service.id }
        if (at < 0) list += service else list[at] = service
        Prefs.put(KEY, toJson(list))
    }

    fun delete(service: OwnSearch) = Prefs.put(KEY, toJson(all.filterNot { it.image == service.image && it.id == service.id }))

    /** The stored form; entries of another type (a settings file's list is untyped) are left out. */
    fun toJson(list: List<*>): String = JSONArray().apply {
        for (s in list) if (s is OwnSearch) put(JSONObject().put("id", s.id).put("kind", s.kind.wire).put("name", s.name)
            .put("url", s.url).put("field", s.field).put("in_app", s.inApp))
    }.toString()

    /**
     * Turns the single addresses of older versions into added services. They keep the ids they
     * had, so the chosen engine, the order, the icons and the history still mean them.
     */
    fun migrate() {
        val sp = Prefs.sp
        if (LEGACY.none(sp::contains)) return
        fun old(key: String) = runSafely { sp.getString(key, null) }.getOrNull()?.trim().orEmpty()
        val inApp = runSafely { sp.getBoolean("text_in_app", false) }.getOrDefault(false)
        val site = old("text_custom_url")
        val upload = old("image_custom_url")
        val found = listOf(
            OwnSearch(TextEngine.SEARXNG.id, OwnSearchKind.SEARXNG, TextEngine.SEARXNG.label, old("searx_url").trimEnd('/'), inApp = inApp),
            OwnSearch(TextEngine.CUSTOM.id, OwnSearchKind.WEBSITE, OwnSearch.nameFor(site), site),
            OwnSearch(ImageProvider.CUSTOM.id, OwnSearchKind.UPLOAD, OwnSearch.nameFor(upload), upload,
                field = SettingsSchema.formFieldName(old("image_custom_field"))),
        ).filter { s -> OwnSearch.accepts(s.kind, s.url) { it.isNotEmpty() } }
        val list = all.filterNot { a -> found.any { it.image == a.image && it.id == a.id } } + found
        sp.edit().apply {
            putString(KEY, toJson(list))
            // The results in the app came from SearXNG whatever the chosen engine was.
            if (inApp && found.any { it.kind == OwnSearchKind.SEARXNG }) putString("text_engine", TextEngine.SEARXNG.id)
            LEGACY.forEach(::remove)
        }.apply()
    }
}
