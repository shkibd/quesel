package org.quesel.core.history

/** The store returns a reversed snapshot. A clock correction can put a later append out of order. */
fun List<HistoryEntry>.newestFirst(): List<HistoryEntry> {
    for (i in 1 until size) {
        val prev = this[i - 1]
        val next = this[i]
        if (prev.time < next.time || (prev.time == next.time && prev.id < next.id)) {
            return sortedWith(compareByDescending<HistoryEntry> { it.time }.thenByDescending { it.id })
        }
    }
    return this
}
