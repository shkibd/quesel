package org.quesel.core.net

/**
 * The user's order of the AI chat providers: Duck.ai, Ask Brave and the custom endpoints, stored
 * as one comma-separated preference. Endpoint ids are the endpoints' own ids behind an `ai:`
 * prefix, so a deleted endpoint disappears from the order and a new one is appended in the
 * default place instead of being hidden.
 */
object AiChatOrder {
    const val DUCKAI = "duckai"
    const val BRAVE = "brave"
    private const val ENDPOINT_PREFIX = "ai:"

    fun endpointId(id: String): String = ENDPOINT_PREFIX + id

    /** The endpoint id inside a chat provider id, or null for a web chat site. */
    fun endpoint(provider: String): String? =
        if (provider.startsWith(ENDPOINT_PREFIX) && provider.length > ENDPOINT_PREFIX.length)
            provider.substring(ENDPOINT_PREFIX.length) else null

    /** Every provider a version knows, in the default order. */
    fun known(endpointIds: List<String>): List<String> =
        listOf(DUCKAI, BRAVE) + endpointIds.distinct().map(::endpointId)

    /**
     * The saved order with unknown and repeated ids dropped and every known provider it does not
     * mention appended. [legacy] is the single chat site older versions stored; it is only used
     * when nothing newer is saved, and it then goes first.
     */
    fun resolve(stored: String?, endpointIds: List<String>, legacy: String? = null): List<String> {
        val value = stored?.takeIf { it.isNotBlank() } ?: legacy.orEmpty()
        return ProviderOrder.resolve(value, known(endpointIds))
    }

    fun store(order: List<String>): String = ProviderOrder.store(order)

    /** The first custom endpoint in [order], skipping the web chat sites before it. */
    fun firstEndpoint(order: List<String>): String? = order.firstNotNullOfOrNull { endpoint(it) }
}
