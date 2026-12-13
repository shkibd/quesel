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

    /** Internal preferences of this migration: `SettingsSchema.isLocalOnly` keeps "api_keys_" out of settings files. */
    private const val INTERNAL_PREFIX = "api_keys_"
    private const val LEGACY_BOUND = INTERNAL_PREFIX + "bound_v1"
    /** + key name: the server a key that could not be opened yet belongs to, saved at the first try. */
    private const val PENDING = INTERNAL_PREFIX + "pending_"

    /**
     * Once, at start and on the settings key queue, so before any edit or import can change an
     * address: every key stored before keys were bound is bound to the server saved for it now
     * (the one it was used with). A key with no saved server is dropped and must be typed again.
     * A key that is stored but does not open now (Keystore busy or locked) keeps the migration
     * pending: its server is remembered at the first try, so it is bound to that server and not
     * to an address edited meanwhile, and until then it is not sent. A failure leaves the flag unset.
     */
    fun bindLegacy() = runSafely {
        val sp = Prefs.sp
        if (sp.getBoolean(LEGACY_BOUND, false)) return@runSafely
        val servers = AiEndpoints.all.associate { AiEndpoints.keyName(it.id) to it.url } + ("libre_key" to Prefs.libreUrl)
        var pending = false
        for (name in Vault.names(App.instance).filter { AiEndpoints.isKeyName(it) || it == "libre_key" }) {
            val stored = Vault.get(App.instance, name)
            if (stored == null) {
                // Vault.get removes a value that can never open; one still there may open later.
                if (Vault.has(App.instance, name)) {
                    pending = true
                    if (!sp.contains(PENDING + name)) sp.edit().putString(PENDING + name, servers[name].orEmpty()).apply()
                }
                continue
            }
            if (BoundKey.read(stored, "") is BoundKey.Read.Unbound) {
                val server = sp.getString(PENDING + name, null) ?: servers[name].orEmpty()
                put(name, if (server.isBlank()) null else BoundKey.bind(server, stored))
            }
            sp.edit().remove(PENDING + name).apply()
        }
        if (!pending) sp.edit().putBoolean(LEGACY_BOUND, true).apply()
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
