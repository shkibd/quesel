package org.quesel.core.net

import org.quesel.core.json.MiniJson

/** What an online service says about a request it refused: "API key not valid" helps, "HTTP 400" does not. */
object ServerReason {
    /** The message in an error answer, as Google, Microsoft, DeepL, LibreTranslate and OpenAI-like services send it, or null. */
    fun of(body: ByteArray): String? {
        if (body.isEmpty() || body.size > MAX_BODY) return null
        val root = try { MiniJson.parse(String(body)) } catch (_: IllegalArgumentException) { return null } // a page, not JSON
        // Google wraps the same object in a list for some of its services.
        val answer = ((root as? List<*>)?.firstOrNull() ?: root) as? Map<*, *> ?: return null
        val error = answer["error"]
        val text = (error as? Map<*, *>)?.get("message") ?: error as? String ?: answer["message"]
        return (text as? String)?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()?.take(MAX_TEXT)
    }

    private const val MAX_BODY = 64 * 1024
    private const val MAX_TEXT = 200
}
