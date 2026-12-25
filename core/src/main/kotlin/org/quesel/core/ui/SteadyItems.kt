package org.quesel.core.ui

/** Which items of a row can slide to their new places without passing each other. */
object SteadyItems {
    /**
     * The items of [after] that were in [before] in the same order: as many as possible, the
     * first ones of [after] when there is a choice. The others trade places with one of these.
     */
    fun <T> of(before: List<T>, after: List<T>): Set<T> {
        val kept = after.filter { it in before }
        val at = kept.map(before::indexOf)
        // The longest row that starts at each item, from the last one back.
        val length = IntArray(kept.size) { 1 }
        val next = IntArray(kept.size) { -1 }
        for (i in kept.indices.reversed()) for (j in i + 1 until kept.size)
            if (at[j] > at[i] && length[j] + 1 > length[i]) { length[i] = length[j] + 1; next[i] = j }
        var i = kept.indices.maxByOrNull { length[it] } ?: return emptySet()
        val steady = LinkedHashSet<T>()
        while (i >= 0) { steady += kept[i]; i = next[i] }
        return steady
    }
}
