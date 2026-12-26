package org.quesel.core.net

import org.quesel.core.json.MiniJson

/** One result read from a search page. The page's text is untrusted: [PageResults.parse] checks every address. */
sealed interface PageResult {
    val url: String
    val site: String
    val title: String
    /** A line the page shows with it: a price, a rating, the start of the text. */
    val extra: String
    /** The site's icon, "" for none. */
    val icon: String
}

/** A picture and the page it is on; [width] and [height] are the original's, 0 when unknown. */
data class PictureResult(
    override val url: String, override val site: String, override val title: String, override val extra: String,
    override val icon: String, val image: String, val width: Int, val height: Int,
) : PageResult

data class LinkResult(
    override val url: String, override val site: String, override val title: String, override val extra: String,
    override val icon: String,
) : PageResult

/** The search's own written answer: [title] a heading for it or "", [text] as Markdown, [note] the page's caution about it. */
data class PageOverview(val title: String, val text: String, val note: String, val sources: List<LinkResult>)

/** Another view of the same search; [url] is "" for the [current] one. */
data class PageTab(val label: String, val url: String, val current: Boolean)

/** What a search site's result page shows, as read by the script the app runs on it. */
data class PageResults(
    /** Whether the page had finished loading. */
    val ready: Boolean,
    /** False on anything but a result page: a consent question, a check for robots. */
    val isResults: Boolean,
    val tabs: List<PageTab>, val overview: PageOverview?, val results: List<PageResult>,
    /** Pictures left out because the page does not know their thumbnail yet. */
    val pending: Int = 0,
    /** AI Mode: the page is a conversation, and [answers] has one entry per turn, "" for one not written yet. */
    val isChat: Boolean = false, val answers: List<PageOverview> = emptyList(),
    /** The page with the results after these, "" when the site names none. */
    val next: String = "",
    /** The site says that it found nothing. */
    val nothing: Boolean = false,
    /** Not a result page yet: the site tests the browser and moves on by itself. */
    val checking: Boolean = false,
) {
    /** These results and those of the page after them, [more]. */
    operator fun plus(more: PageResults): PageResults =
        copy(results = (results + more.results).distinct(), next = more.next, pending = more.pending)

    companion object {
        private const val MAX_RESULTS = 200
        private const val MAX_TURNS = 50
        private const val MAX_TITLE = 300
        private const val MAX_TEXT = 12_000
        private const val MAX_URL = 8_192
        /** A thumbnail inside the page; larger ones are not thumbnails. */
        private const val MAX_DATA = 1 shl 20
        private val DATA_IMAGE = Regex("data:image/(png|jpeg|webp|gif);base64,[A-Za-z0-9+/=]+")

        /** Reads the script's answer from a page of [site]; null when it is not one. */
        fun parse(json: String, site: ResultSite): PageResults? = Reader(site).read(json)
    }

    private class Reader(private val site: ResultSite) {
        fun read(json: String): PageResults? {
            val root = try { MiniJson.parse(json) } catch (_: IllegalArgumentException) { null } // the page interfered with the script
            if (root !is Map<*, *>) return null
            val items = root.objects("items")
            return PageResults(
                ready = root["ready"] == true, isResults = root["page"] == true,
                tabs = root.objects("tabs").mapNotNull(::tab),
                overview = (root["overview"] as? Map<*, *>)?.let(::overview)?.takeIf { it.text.isNotEmpty() },
                results = items.mapNotNull(::result).distinct().take(MAX_RESULTS),
                pending = items.count { it["kind"] == "image" && it["image"] == "" },
                isChat = root["chat"] == true, answers = root.objects("answers").take(MAX_TURNS).map(::overview),
                next = root.text("next", MAX_URL).takeIf(site::isResults).orEmpty(), nothing = root["nothing"] == true, checking = root["checking"] == true,
            )
        }

        private fun tab(o: Map<*, *>): PageTab? {
            val current = o["current"] == true
            val url = if (current) "" else o.text("url", MAX_URL)
            val label = o.text("label", 60)
            return PageTab(label, url, current).takeIf { label.isNotEmpty() && (current || site.isResults(url)) }
        }

        private fun overview(o: Map<*, *>) = PageOverview(o.text("title", MAX_TITLE), o.text("text", MAX_TEXT),
            o.text("note", MAX_TITLE), o.objects("sources").mapNotNull(::link).distinct())

        private fun result(o: Map<*, *>): PageResult? {
            if (o["kind"] != "image") return link(o)
            val image = picture(o.text("image", MAX_DATA))
            val link = link(o) ?: return null
            if (image.isEmpty()) return null
            return PictureResult(link.url, link.site, link.title, link.extra, link.icon, image, o.size("w"), o.size("h"))
        }

        private fun link(o: Map<*, *>): LinkResult? {
            val url = o.text("url", MAX_URL)
            val title = o.text("title", MAX_TITLE)
            if (title.isEmpty() || !(url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true))) return null
            return LinkResult(url, o.text("site", MAX_TITLE), title, o.text("extra", MAX_TITLE), picture(o.text("icon", MAX_DATA)))
        }

        /** [url] when it is a picture in the page itself or on the site's picture servers, else "". */
        private fun picture(url: String): String = url.takeIf { DATA_IMAGE.matches(it) || site.isPicture(it) }.orEmpty()

        private fun Map<*, *>.objects(key: String): List<Map<*, *>> = (this[key] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
        /** The text at [key]; one longer than [max] is cut, so an address that long no longer passes its check. */
        private fun Map<*, *>.text(key: String, max: Int): String = (this[key] as? String).orEmpty().trim().let { if (it.length > max) it.take(max) else it }
        private fun Map<*, *>.size(key: String): Int = ((this[key] as? Number)?.toLong() ?: 0L).coerceIn(0L, 100_000L).toInt()
    }
}
