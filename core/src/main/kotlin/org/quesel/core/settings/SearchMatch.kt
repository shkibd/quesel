package org.quesel.core.settings

import java.util.Locale

/** How a typed query matches a row of the settings search: all its words must be somewhere in what is known about the row. */
class SearchMatch(query: String) {
    private val whole = fold(query)
    private val words = whole.split(' ').filter { it.isNotEmpty() }

    val isEmpty: Boolean get() = words.isEmpty()

    /** Whether every word is in [text], which was [fold]ed before. */
    fun matches(text: String): Boolean = words.all { it in text }

    /** Lower comes first: the row of that very name, one that starts with it, one that has it in its name, any other. */
    fun rank(title: String): Int {
        val t = fold(title)
        return when {
            t == whole -> 0
            t.startsWith(whole) -> 1
            matches(t) -> 2
            else -> 3
        }
    }

    /** The first of [names] (choices of a setting) that has every word: why a row without them in its name was found. */
    fun named(names: List<String>): String? = names.filter { matches(fold(it)) }.minByOrNull(::rank)

    companion object {
        fun fold(text: String): String = text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    }
}
