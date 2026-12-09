package org.quesel.core.net

/**
 * Reads host names from the blocklist formats users paste or download:
 *  - hosts files: `0.0.0.0 host` or `127.0.0.1 host`, one per line, `#` starts a comment;
 *  - plain lists: one host per line;
 *  - Adblock-style rules of the form `||host^`.
 *
 * Everything else (`!` comments, exception rules, element rules, IP addresses, ports, wildcards
 * in the middle of a name) is ignored. Names are lowercased; a name blocks its subdomains too,
 * which is how the in-app result blocker compares hosts.
 */
object BlocklistParser {
    private val HOSTS_PREFIXES = setOf("0.0.0.0", "127.0.0.1")

    /** Whitespace between the address and the host name; compiled once, not once per list line. */
    private val WHITESPACE = Regex("\\s+")

    fun parse(text: String): Set<String> {
        val hosts = LinkedHashSet<String>()
        for (raw in text.lineSequence()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue
            // Hosts files may end a line with " # comment"; element rules have no space there.
            val line = trimmed.substringBefore(" #").substringBefore("\t#").trim()
            if (line.isEmpty()) continue
            val host = when {
                line.startsWith("||") -> line.takeIf { it.endsWith("^") }?.removePrefix("||")?.dropLast(1)
                else -> {
                    val tokens = line.split(WHITESPACE)
                    when {
                        tokens.size == 1 -> tokens[0]
                        tokens.size >= 2 && tokens[0] in HOSTS_PREFIXES -> tokens[1]
                        else -> null
                    }
                }
            } ?: continue
            normalized(host)?.let { hosts.add(it) }
        }
        return hosts
    }

    /** A lowercase DNS name with at least two labels; IP addresses and single labels are rejected. */
    private fun normalized(raw: String): String? {
        val host = raw.trim().removeSuffix(".").lowercase()
        if (host.isEmpty() || host.length > 253) return null
        val labels = host.split('.')
        if (labels.size < 2) return null
        if (labels.any { it.isEmpty() || it.length > 63 }) return null
        if (labels.any { label -> label.any { !(it.isLetterOrDigit() || it == '-' || it == '_') } }) return null
        // An all-numeric last label is an IP address, not a domain.
        if (labels.last().all { it.isDigit() }) return null
        return host
    }
}
