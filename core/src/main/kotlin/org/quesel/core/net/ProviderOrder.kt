package org.quesel.core.net

/**
 * The user's order of the search providers, stored as one comma-separated
 * preference. The saved value may be old, edited by hand or written by a file that does not
 * know every provider, so [resolve] keeps the known names in the saved order, drops unknown
 * and repeated names, and appends every known provider the value does not mention. An old
 * setting therefore never hides a provider added in a later version.
 */
object ProviderOrder {
    /** The known providers in the order stored in [stored], then the ones it does not mention. */
    fun resolve(stored: String?, known: List<String>): List<String> {
        val order = LinkedHashSet<String>()
        for (raw in stored.orEmpty().split(',')) {
            val id = raw.trim()
            if (id.isNotEmpty() && id in known) order += id
        }
        order += known
        return order.toList()
    }

    /**
     * The providers of [order] that are offered: without the ones switched off in [hidden] (comma
     * separated too), but always with [chosen], the one searches go to.
     */
    fun offered(order: List<String>, hidden: String, chosen: String): List<String> {
        val off = hidden.split(',').mapTo(HashSet()) { it.trim() }
        return order.filter { it == chosen || it !in off }
    }

    /** The preference value for [order]. */
    fun store(order: List<String>): String = order.joinToString(",")

    /**
     * The one provider after [primary] in [order], or null when [primary] is the last one or is
     * not in the list. There is no wrap-around: a failed last provider has no fallback.
     */
    fun next(order: List<String>, primary: String): String? {
        val at = order.indexOf(primary)
        return if (at >= 0 && at + 1 < order.size) order[at + 1] else null
    }
}
