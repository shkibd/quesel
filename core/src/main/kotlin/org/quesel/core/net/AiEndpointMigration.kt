package org.quesel.core.net

/** The single endpoint older versions stored, after checking it can be added to the list. */
data class LegacyAiEndpoint(val name: String, val url: String, val model: String)

/**
 * The legacy single AI endpoint (`ai_url`, `ai_model`) when it becomes a list entry. It needs a
 * model to be usable, and an import must not add a second entry for a URL the list already has.
 */
object AiEndpointMigration {
    /** The legacy endpoint with the model as its name, or null when incomplete or already stored. */
    fun legacy(url: String?, model: String?, existingUrls: Collection<String>): LegacyAiEndpoint? {
        val address = url.orEmpty().trim().trimEnd('/')
        val name = model.orEmpty().trim()
        if (address.isEmpty() || name.isEmpty()) return null
        if (existingUrls.any { it.trim().trimEnd('/') == address }) return null
        return LegacyAiEndpoint(name, address, name)
    }
}
