package org.quesel.core.net

import org.quesel.core.json.MiniJson
import org.quesel.core.settings.SettingsImport
import org.quesel.core.settings.SettingsSchema

/** What a search service the user added is, which decides how its address is used; [wire] is stored. */
enum class OwnSearchKind(val wire: String) {
    /** A SearXNG server; the address is its start page. */
    SEARXNG("searxng"),
    /** Any site with a search address; %s stands for the words. */
    WEBSITE("website"),
    /** A server a picture is uploaded to; it answers with the address of the result page. */
    UPLOAD("upload"),
    ;

    companion object {
        fun of(wire: String?): OwnSearchKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * A search service the user added. [id] stands in the order, the history and the icon choices
 * beside the ids of the built-in services. [field] is the form field of an [OwnSearchKind.UPLOAD];
 * [inApp] shows the results of a SearXNG server in the app's own list, without its page.
 */
data class OwnSearch(
    val id: String, val kind: OwnSearchKind, val name: String, val url: String,
    val field: String = DEFAULT_FIELD, val inApp: Boolean = false,
) {
    val image: Boolean get() = kind == OwnSearchKind.UPLOAD

    companion object {
        const val DEFAULT_FIELD = "image"
        const val NEW_ID = "own_"
        /** The fields an entry has; anything else in a file is not stored back. */
        private val FIELDS = setOf("id", "kind", "name", "url", "field", "in_app")
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
        private const val MAX = 32
        private const val MAX_URL = 2048
        private const val MAX_NAME = 200

        /** Whether [id] is one an added service has: a new one, or what the single settings of older versions became. */
        fun isOwn(id: String): Boolean = id.startsWith(NEW_ID) || id == TextEngine.SEARXNG.id || id == TextEngine.CUSTOM.id

        fun isId(id: String): Boolean = ID.matches(id)

        /** Whether [url] can be the address of a [kind]; [isAllowedUrl] is the app's network rule. */
        fun accepts(kind: OwnSearchKind, url: String, isAllowedUrl: (String) -> Boolean): Boolean = url.length <= MAX_URL && when (kind) {
            // The words may not decide which server gets them.
            OwnSearchKind.WEBSITE -> SettingsImport.isCustomSearchTemplate(url) && isAllowedUrl(url.replace("%s", "q"))
            else -> isAllowedUrl(url)
        }

        /** What a service without a name is called: the host of its address. */
        fun nameFor(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?')
            .substringAfterLast('@').substringBeforeLast(':').removePrefix("www.").ifEmpty { url }

        /**
         * The services stored in [raw], and whether some of it was left out: an entry without a
         * usable id, kind or address, a second one with the same id, or one over the limit. Null
         * when it is no list at all.
         */
        fun parse(raw: String, isAllowedUrl: (String) -> Boolean): Pair<List<OwnSearch>, Boolean>? {
            val list = try { MiniJson.parse(raw) } catch (_: IllegalArgumentException) { return null } as? List<*> ?: return null
            var dropped = false
            val out = LinkedHashMap<String, OwnSearch>()
            for (item in list) {
                val entry = item as? Map<*, *>
                val one = entry?.let { read(it, isAllowedUrl) }
                // Web and picture services are two lists: "custom" may stand in both.
                val key = "${one?.image}/${one?.id}"
                if (one == null || out.size >= MAX || key in out) { dropped = true; continue }
                if (entry.keys.any { it !in FIELDS }) dropped = true
                out[key] = one
            }
            return out.values.toList() to dropped
        }

        private fun read(o: Map<*, *>, isAllowedUrl: (String) -> Boolean): OwnSearch? {
            val id = (o["id"] as? String)?.takeIf { isId(it) && isOwn(it) } ?: return null
            val kind = OwnSearchKind.of(o["kind"] as? String) ?: return null
            val url = (o["url"] as? String)?.trim()?.takeIf { accepts(kind, it, isAllowedUrl) } ?: return null
            val name = (o["name"] as? String)?.trim().orEmpty()
            if (name.length > MAX_NAME) return null
            return OwnSearch(id, kind, name.ifEmpty { nameFor(url) }, url,
                SettingsSchema.formFieldName(o["field"] as? String ?: DEFAULT_FIELD), o["in_app"] == true)
        }
    }
}
