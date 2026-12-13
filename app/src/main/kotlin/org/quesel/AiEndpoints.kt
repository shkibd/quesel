package org.quesel

import org.json.JSONArray
import org.json.JSONObject
import org.quesel.core.net.AiChatOrder
import org.quesel.core.net.AiEndpointMigration
import org.quesel.core.net.BoundKey

/** One OpenAI-compatible endpoint. [url] is the base URL that [org.quesel.net.Engines] extends with /chat/completions. */
data class AiEndpoint(val id: String, val name: String, val url: String, val model: String)

/**
 * The custom AI endpoints, kept in one JSON string in the app preferences; API keys stay in the
 * [Vault] under a name of their own so they are never exported with the settings. An order entry
 * uses [AiChatOrder.endpointId], so removing an endpoint also removes it from the chat order.
 */
object AiEndpoints {
    private const val KEY = "ai_endpoints"

    /** The saved endpoints in their own order; a malformed entry is skipped, not repaired. */
    val all: List<AiEndpoint> get() = parse(runSafely { Prefs.sp.getString(KEY, null) }.getOrNull()) // a value of another type reads as no list

    /** The endpoints a request can use: a model is needed to ask anything. */
    val usable: List<AiEndpoint> get() = all.filter { it.model.isNotEmpty() }

    /**
     * The stored JSON form of an endpoint list that
     * [org.quesel.core.settings.SettingsImport.endpoints] has already filtered.
     */
    fun toJson(list: List<*>): String {
        val arr = JSONArray()
        for (entry in list) if (entry is Map<*, *>) arr.put(JSONObject(entry))
        return arr.toString()
    }

    fun get(id: String): AiEndpoint? = all.firstOrNull { it.id == id }

    fun newId(): String = "e" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)

    private const val KEY_PREFIX = "secret_ai_key_"
    fun keyName(id: String): String = KEY_PREFIX + id

    /** [endpoint]'s key, only when [endpoint]'s address (the one the request uses) is the server it was stored for. */
    fun key(endpoint: AiEndpoint): String? = boundKey(keyName(endpoint.id), endpoint.url)

    /**
     * The Vault secret [name] for a request to [server], or null when it was stored for another
     * server ([BoundKey]). A key from an older version, or typed before its server address, is
     * bound to the server it is first used with.
     */
    fun boundKey(name: String, server: String): String? {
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
    private val keyRevision = java.util.concurrent.atomic.AtomicInteger()
    fun keyRevision(): Int = keyRevision.get()

    private fun putKey(name: String, value: String?) {
        keyRevision.incrementAndGet()
        Vault.put(App.instance, name, value)
        keyRevision.incrementAndGet() // also after: a request that read the old key meanwhile must not cache under the new revision
    }

    /** The first custom endpoint in the AI chat order; null when there is none. */
    fun firstInChatOrder(): AiEndpoint? {
        val list = usable
        if (list.isEmpty()) return null
        val id = AiChatOrder.firstEndpoint(AiChatOrder.resolve(Prefs.chatOrder, list.map { it.id })) ?: return null
        return list.firstOrNull { it.id == id }
    }

    /**
     * Adds or updates one endpoint. A blank [key] keeps the stored key, [removeKey] deletes it;
     * [id] null adds a new endpoint. A key never follows its endpoint to another server: when the
     * address's scheme, host or port changes, a stored key is deleted unless a new one is given.
     * Returns the saved endpoint.
     */
    fun save(id: String?, name: String, url: String, model: String, key: String?, removeKey: Boolean): AiEndpoint {
        val list = all.toMutableList()
        val existing = id?.let { old -> list.indexOfFirst { it.id == old }.takeIf { it >= 0 } }
        val endpoint = AiEndpoint(
            id = existing?.let { list[it].id } ?: newId(),
            name = name.trim().ifBlank { model.trim() }.ifBlank { App.instance.getString(R.string.set_ai_endpoint) },
            url = url.trim().trimEnd('/'),
            model = model.trim(),
        )
        val moved = existing != null && !sameServer(list[existing].url, endpoint.url)
        if (existing == null) list += endpoint else list[existing] = endpoint
        store(list)
        // The key is stored bound to this address, so even if this write fails after the list was
        // stored, an older key is never sent to the new address ([key] checks the binding).
        when {
            removeKey || (moved && key.isNullOrBlank()) -> putKey(keyName(endpoint.id), null)
            !key.isNullOrBlank() -> putKey(keyName(endpoint.id), BoundKey.bind(endpoint.url, key))
        }
        return endpoint
    }

    /** Whether two endpoint addresses reach the same server (scheme, host and port). */
    fun sameServer(a: String, b: String): Boolean = BoundKey.sameServer(a, b)

    /**
     * After a settings import replaced the endpoint list: the keys of endpoints that are gone, or
     * whose address now points at another server, are deleted, so an imported file cannot send a
     * stored key somewhere else.
     */
    fun dropMovedKeys(before: List<AiEndpoint>) {
        val now = all.associateBy { it.id }
        for (old in before) {
            val new = now[old.id]
            if (new == null || !sameServer(old.url, new.url)) putKey(keyName(old.id), null)
        }
    }

    /** Deletes an endpoint and the API key it stored. */
    fun delete(id: String) {
        store(all.filterNot { it.id == id })
        putKey(keyName(id), null)
    }

    /**
     * Removes the stored key of every endpoint: a settings reset clears the endpoint list, and a key
     * whose endpoint is gone could never be used or deleted again.
     */
    fun forgetAllKeys() {
        Vault.names(App.instance).filter { it.startsWith(KEY_PREFIX) }.forEach { putKey(it, null) }
    }

    fun store(list: List<AiEndpoint>) {
        val arr = JSONArray()
        for (e in list) arr.put(JSONObject().put("id", e.id).put("name", e.name).put("url", e.url).put("model", e.model))
        Prefs.put(KEY, arr.toString())
    }

    private fun parse(raw: String?): List<AiEndpoint> {
        if (raw.isNullOrBlank()) return emptyList()
        return runSafely {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val url = o.optString("url").trim().trimEnd('/')
                val model = o.optString("model").trim()
                if (url.isEmpty()) return@mapNotNull null
                AiEndpoint(id, o.optString("name").trim().ifBlank { model.ifBlank { App.instance.getString(R.string.set_ai_endpoint) } }, url, model)
            }.distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    /**
     * Turns the settings of older versions into the list: one endpoint named after its model,
     * with the key that was stored for it, unless the same URL is already stored. Also retires
     * the old chat site, whose choice now goes first in the AI chat order.
     */
    fun migrate() {
        val sp = Prefs.sp
        val stored = all
        val legacy = AiEndpointMigration.legacy(
            sp.getString("ai_url", null), sp.getString("ai_model", null), stored.map { it.url })
        if (legacy != null) {
            val endpoint = AiEndpoint(newId(), legacy.name, legacy.url, legacy.model)
            store(stored + endpoint)
            Vault.get(App.instance, "ai_key")?.let { putKey(keyName(endpoint.id), BoundKey.bind(endpoint.url, it)) }
            Vault.put(App.instance, "ai_key", null)
        }
        if (sp.contains("ai_url") || sp.contains("ai_model")) sp.edit().remove("ai_url").remove("ai_model").apply()
        if (sp.contains("chat_site")) {
            if (!sp.contains("chat_order")) {
                val order = AiChatOrder.resolve(null, usable.map { it.id }, legacy = sp.getString("chat_site", null))
                Prefs.put("chat_order", AiChatOrder.store(order))
            }
            sp.edit().remove("chat_site").apply()
        }
    }
}
