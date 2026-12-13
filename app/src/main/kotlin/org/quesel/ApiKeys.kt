package org.quesel

import org.quesel.core.net.BoundKey

/**
 * API keys that belong to one server (the AI endpoints' and LibreTranslate's): stored with that
 * server and checked against the address a request is about to use ([BoundKey]).
 */
object ApiKeys {
    /**
     * The Vault secret [name] for a request to [server], or null when it was stored for another
     * server or for none. A key is never bound on read: the address may have just been edited, and
     * the key would follow it. Keys from older versions are bound at start ([bindLegacy]); a
     * LibreTranslate key typed before its address is bound when the address is set.
     */
    fun bound(name: String, server: String): String? {
        val stored = Vault.get(App.instance, name) ?: return null
        return (BoundKey.read(stored, server) as? BoundKey.Read.Match)?.key
    }

    private const val LEGACY_BOUND = "api_keys_bound_v1"

    /**
     * Once, at start and on the settings key queue, so before any edit or import can change an
     * address: every key stored before keys were bound is bound to the server saved for it now
     * (the one it was used with). A key with no saved server is dropped and must be typed again.
     * A failure (Keystore) leaves the flag unset: the next start tries again, and until then
     * unbound keys are not sent.
     */
    fun bindLegacy() = runSafely {
        if (Prefs.sp.getBoolean(LEGACY_BOUND, false)) return@runSafely
        val servers = AiEndpoints.all.associate { AiEndpoints.keyName(it.id) to it.url } + ("libre_key" to Prefs.libreUrl)
        for (name in Vault.names(App.instance).filter { AiEndpoints.isKeyName(it) || it == "libre_key" }) {
            val stored = Vault.get(App.instance, name) ?: continue
            if (BoundKey.read(stored, "") !is BoundKey.Read.Unbound) continue
            val server = servers[name].orEmpty()
            put(name, if (server.isBlank()) null else BoundKey.bind(server, stored))
        }
        Prefs.sp.edit().putBoolean(LEGACY_BOUND, true).apply()
    }.onFailure { if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "legacy keys not bound: ${it.javaClass.simpleName}") }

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
