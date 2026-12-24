package org.quesel.core.history

import org.quesel.core.json.MiniJson
import java.util.Locale

/** The kinds of entry the overlay records; [wire] is the string stored in the history log. */
enum class HistoryKind(val wire: String) {
    TEXT("text"), // web search
    IMAGE("image"), // image search
    IMAGE_TEXT("image_text"), // image search refined with words
    AI("ai"), // AI question
    TRANSLATE("translate"), // translation of a selection
    TRANSLATE_SCREEN("translate_screen"), // translation of the whole screen
    CODE("code"), // a QR/barcode result was opened
    SOUND("sound"); // a song named by a sound search

    companion object {
        fun of(wire: String?): HistoryKind? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * One recorded search: what the overlay sent and when. [time] and [id] are epoch milliseconds.
 * [text] is the query, the translated text, the AI question or the code's content. [from] and
 * [to] are a translation's language pair (ISO codes). [thumbnail] is the file name of a small
 * JPEG in the app's private history directory, or empty. [shortened]: [text] was cut to fit, or
 * the result address was too long to keep; the entry can then only be copied, never reopened.
 */
data class HistoryEntry(
    val id: Long,
    val time: Long,
    val kind: HistoryKind,
    val provider: String = "",
    val text: String = "",
    val sourceApp: String = "",
    val url: String = "",
    val from: String = "",
    val to: String = "",
    val thumbnail: String = "",
    val shortened: Boolean = false,
)

/** Entries kept by [HistoryLog.prune], and the entries it dropped (their thumbnails can go too). */
class Pruned(val kept: List<HistoryEntry>, val removed: List<HistoryEntry>)

/**
 * Search history as JSON lines: one entry per line, append-friendly, no database and no library.
 * A line that does not parse is skipped when reading, so a truncated write costs one entry, not
 * the file. Kept in `core/` so pruning, filtering and serialisation are unit-tested on the JVM.
 */
object HistoryLog {
    /** Entries kept; older ones are dropped with their thumbnails. */
    const val CAP = 1000

    fun encode(entry: HistoryEntry): String = buildString {
        append("{\"v\":1")
        append(",\"id\":").append(entry.id)
        append(",\"t\":").append(entry.time)
        append(",\"k\":").append(quote(entry.kind.wire))
        appendField("p", entry.provider)
        appendField("q", entry.text)
        appendField("a", entry.sourceApp)
        appendField("u", entry.url)
        appendField("l", entry.from)
        appendField("g", entry.to)
        appendField("th", entry.thumbnail)
        if (entry.shortened) append(",\"s\":1")
        append('}')
    }

    /** A line whose kind is not one of [HistoryKind] is skipped, like any other unreadable line. */
    fun decode(line: String): HistoryEntry? {
        val o = runCatching { MiniJson.parse(line) }.getOrNull() as? Map<*, *> ?: return null
        val id = o["id"] as? Long ?: return null
        val time = o["t"] as? Long ?: return null
        val kind = HistoryKind.of(o["k"] as? String) ?: return null
        fun s(key: String) = (o[key] as? String).orEmpty()
        return HistoryEntry(id, time, kind, s("p"), s("q"), s("a"), s("u"), s("l"), s("g"), s("th"), o["s"] == 1L)
    }

    /**
     * Newest [cap] entries no older than [keepDays] days. [keepDays] 0 means no age limit.
     * [kept] is in chronological order (oldest first); [removed] is everything else.
     */
    fun prune(entries: List<HistoryEntry>, now: Long, keepDays: Int, cap: Int = CAP): Pruned {
        val cutoff = if (keepDays > 0) now - keepDays * 86_400_000L else Long.MIN_VALUE
        val fresh = entries.filter { it.time >= cutoff }.sortedWith(compareBy({ it.time }, { it.id }))
        val kept = if (fresh.size > cap) fresh.takeLast(cap) else fresh
        val keptIds = kept.mapTo(HashSet()) { it.id }
        return Pruned(kept, entries.filter { it.id !in keptIds })
    }

    /** The lowercase fields [filter] searches in one entry. */
    fun haystack(e: HistoryEntry): String =
        (e.text + " " + e.provider + " " + e.kind.wire + " " + e.sourceApp + " " + e.from + " " + e.to).lowercase(Locale.ROOT)

    /** Entries whose text, provider, kind or language pair contain every word of [query]. */
    fun filter(entries: List<HistoryEntry>, query: String): List<HistoryEntry> =
        filter(entries, entries.map { haystack(it) }, query)

    /** [filter] with the lowercase haystacks built once (when the list is loaded, off the UI thread). */
    fun filter(entries: List<HistoryEntry>, haystacks: List<String>, query: String): List<HistoryEntry> {
        val words = query.lowercase(Locale.ROOT).split(' ', '\t', '\n').filter { it.isNotBlank() }
        if (words.isEmpty()) return entries
        require(haystacks.size == entries.size) { "one haystack per entry" }
        return entries.filterIndexed { i, _ -> words.all { it in haystacks[i] } }
    }

    private fun StringBuilder.appendField(name: String, value: String) {
        if (value.isNotEmpty()) append(",\"").append(name).append("\":").append(quote(value))
    }

    private fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2).append('"')
        for (c in s) when (c) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (c < ' ') sb.append("\\u").append(c.code.toString(16).padStart(4, '0')) else sb.append(c)
        }
        return sb.append('"').toString()
    }
}
