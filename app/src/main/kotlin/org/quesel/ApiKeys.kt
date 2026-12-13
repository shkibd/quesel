package org.quesel

import org.quesel.core.net.BoundKey

/**
 * API keys that belong to one server (the AI endpoints' and LibreTranslate's): stored with that
 * server and checked against the address a request is about to use ([BoundKey]).
 */
object ApiKeys {
    /**
     * The Vault secret [name] for a request to [server], or null when it was stored for another
     * server. A key from an older version, or typed before its server address, is bound to the
     * server it is first used with.
     */
    fun bound(name: String, server: String): String? {
        val stored = Vault.get(App.instance, name) ?: return null
        return when (val r = BoundKey.read(stored, server)) {
            is BoundKey.Read.Match -> r.key
            is BoundKey.Read.Unbound -> {
                if (server.isNotBlank()) runSafely { Vault.put(App.instance, name, BoundKey.bind(server, r.key)) }
                    .onFailure { if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "key not bound: ${it.javaClass.simpleName}") }
                r.key
            }
            BoundKey.Read.Elsewhere -> null
        }
    }

    /**
     * Changes whenever an endpoint key is stored or removed. Cached answers are keyed with it (and
     * the endpoint id), so an answer made with one key or account is not replayed for another.
     * It lives in memory like the answers it separates.
     */
    private val revision = java.util.concurrent.atomic.AtomicInteger()
    fun revision(): Int = revision.get()

    /** Stores or removes ([value] null) an endpoint key, moving [revision] on. */
    fun put(name: String, value: String?) {
        revision.incrementAndGet()
        Vault.put(App.instance, name, value)
        revision.incrementAndGet() // also after: a request that read the old key meanwhile must not cache under the new revision
    }
}
