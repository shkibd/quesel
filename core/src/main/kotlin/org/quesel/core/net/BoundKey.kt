package org.quesel.core.net

/**
 * An API key stored together with the server it was entered for. The settings write a key and
 * the server address separately (and an import, a failed Keystore write or a killed process can
 * leave one without the other), so the key is checked against the address again when it is
 * read: a key is only ever handed to the server it was stored for.
 */
object BoundKey {
    /** Marks a stored value as bound; a value without it was stored by an older version. */
    private const val MARK = "quesel-bound:v1\n"

    /** What a stored value means for the server a request is about to reach. */
    sealed class Read {
        /** Stored for this server. */
        data class Match(val key: String) : Read()
        /** Stored before keys were bound, or before the server address was set: bind it now. */
        data class Unbound(val key: String) : Read()
        /** Stored for another server: it must not be sent. */
        object Elsewhere : Read()
    }

    /**
     * The stored form of [key] for [server]; a blank [server] stores it unbound. The key is trimmed
     * here: once the server is in front of it, trimming the stored value cannot reach its start.
     */
    fun bind(server: String, key: String): String =
        if (server.isBlank()) key.trim() else MARK + server.trim() + "\n" + key.trim()

    /** [stored] checked against [server], the address the request is about to use. */
    fun read(stored: String, server: String): Read {
        if (!stored.startsWith(MARK)) return Read.Unbound(stored)
        val rest = stored.substring(MARK.length)
        val cut = rest.indexOf('\n')
        if (cut < 0) return Read.Elsewhere // damaged: never guess which server it was for
        val boundTo = rest.substring(0, cut)
        return if (sameServer(boundTo, server)) Read.Match(rest.substring(cut + 1)) else Read.Elsewhere
    }

    /** Whether two addresses reach the same server: scheme, host and port (default 80/443). */
    fun sameServer(a: String, b: String): Boolean {
        val x = origin(a) ?: return false
        return x == origin(b)
    }

    private fun origin(url: String): Triple<String, String, Int>? {
        val u = try {
            java.net.URI(url.trim())
        } catch (e: java.net.URISyntaxException) {
            return null // not an address: matches nothing
        }
        val scheme = u.scheme?.lowercase() ?: return null
        val host = u.host?.lowercase() ?: return null
        val port = if (u.port >= 0) u.port else if (scheme == "http") 80 else 443
        return Triple(scheme, host, port)
    }
}
