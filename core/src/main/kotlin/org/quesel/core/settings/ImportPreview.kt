package org.quesel.core.settings

import org.quesel.core.json.MiniJson
import java.net.URI

/**
 * Per-key summaries for the import confirmation. The imported file is untrusted, so a value
 * shown for consent is reduced to a bounded single-line summary (counts and hosts for the
 * endpoint and blocklist settings, never their raw multi-line/huge text), with control, newline
 * and Unicode bidi characters removed.
 */
object ImportPreview {
    /** A displayed line is capped to this many characters, ellipsis included. */
    const val MAX_LINE = 160
    private const val MAX_DETAIL = 100
    private const val MAX_HOST = 48
    private const val MAX_HOSTS = 4

    enum class Kind { TEXT, ENDPOINTS, URLS, HOSTS }
    class Summary(val kind: Kind, val count: Int, val detail: String)

    /** A bounded summary for sensitive setting [key]'s imported [value]. */
    fun describe(key: String, value: String): Summary = when (key) {
        "ai_endpoints" -> endpoints(value)
        "web_block_urls" -> urls(value)
        "web_block_extra" -> Summary(Kind.HOSTS, rules(value), "")
        else -> Summary(Kind.TEXT, 0, sanitize(value))
    }

    /**
     * Cleans one untrusted string for display: line breaks and whitespace become single spaces,
     * control and Unicode bidi characters are stripped, and the result is capped at [max] chars.
     */
    fun sanitize(raw: String, max: Int = MAX_LINE): String {
        if (max <= 0) return ""
        val out = StringBuilder(minOf(raw.length, max + 1))
        var pendingSpace = false
        var i = 0
        while (i < raw.length && out.length <= max) {
            val c = raw[i++]
            when {
                c == '\n' || c == '\r' || c == '\t' || c == '\u000B' || c == '\u000C' || c == '\u0085' ||
                    c == '\u2028' || c == '\u2029' || Character.isWhitespace(c) -> pendingSpace = out.isNotEmpty()
                Character.isISOControl(c) || isBidi(c) -> Unit
                else -> {
                    if (pendingSpace) { out.append(' '); pendingSpace = false }
                    out.append(c)
                }
            }
        }
        return cap(out.toString().trim(), max)
    }

    /** Caps [raw] to [max] characters with an ellipsis, never splitting a surrogate pair. */
    fun cap(raw: String, max: Int = MAX_LINE): String {
        if (max <= 0) return ""
        if (raw.length <= max) return raw
        var cut = max - 1
        if (cut > 0 && Character.isHighSurrogate(raw[cut - 1])) cut--
        return raw.substring(0, cut).trimEnd() + "…"
    }

    private fun isBidi(c: Char): Boolean =
        c == '\u061C' || c == '\u200E' || c == '\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    private fun endpoints(value: String): Summary {
        val parsed = try {
            MiniJson.parse(value)
        } catch (_: IllegalArgumentException) {
            // A value the schema accepted is JSON; a malformed one is shown as plain bounded text.
            return Summary(Kind.TEXT, 0, sanitize(value))
        }
        val list = parsed as? List<*> ?: return Summary(Kind.TEXT, 0, sanitize(value))
        val urls = list.mapNotNull { (it as? Map<*, *>)?.get("url") as? String }
        return Summary(Kind.ENDPOINTS, list.size, hosts(urls))
    }

    private fun urls(value: String): Summary {
        val urls = value.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }.toList()
        return Summary(Kind.URLS, urls.size, hosts(urls))
    }

    private fun rules(value: String): Int = value.lineSequence().count {
        val t = it.trim()
        t.isNotEmpty() && !t.startsWith("#") && !t.startsWith("!")
    }

    private fun hosts(urls: List<String>): String {
        val seen = LinkedHashSet<String>()
        var more = false
        for (url in urls) {
            val host = sanitize(hostOf(url) ?: url, MAX_HOST)
            if (host.isEmpty() || !seen.add(host)) continue
            if (seen.size > MAX_HOSTS) { seen.remove(host); more = true; break }
        }
        return sanitize(seen.joinToString(", ") + if (more) ", …" else "", MAX_DETAIL)
    }

    private fun hostOf(url: String): String? = try {
        URI(url.trim()).host?.takeIf { it.isNotBlank() }
    } catch (_: java.net.URISyntaxException) {
        null // a malformed address from an untrusted file is summarized by its sanitized text instead
    }
}
