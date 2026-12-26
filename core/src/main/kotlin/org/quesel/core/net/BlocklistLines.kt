package org.quesel.core.net

/**
 * The blocklists setting as text: one URL per line. A line `# URL` is a list that is switched off
 * but kept. Every other comment belongs to the user and stays where it is.
 */
object BlocklistLines {
    data class Entry(val url: String, val on: Boolean)

    /** The lists in their order; one that is there twice counts as on when either line is. */
    fun entries(text: String): List<Entry> = text.lineSequence().mapNotNull(::entry).groupBy { it.url }
        .map { (url, lines) -> Entry(url, lines.any { it.on }) }

    /** [text] with the list [url] on or off, added at the end when it is not there yet. */
    fun switched(text: String, url: String, on: Boolean): String {
        val line = if (on) url else "# $url"
        var found = false
        val lines = text.lines().mapNotNull {
            if (entry(it)?.url != url) it else if (found) null else line.also { found = true }
        }
        return join(if (found) lines else lines + line)
    }

    fun without(text: String, url: String): String = join(text.lines().filter { entry(it)?.url != url })

    private fun join(lines: List<String>) = lines.filter { it.isNotBlank() }.joinToString("\n")

    private fun entry(line: String): Entry? {
        val t = line.trim()
        val on = !t.startsWith("#")
        val url = t.trimStart('#').trim()
        val address = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
        return if (address && url.none { it.isWhitespace() }) Entry(url, on) else null
    }
}
