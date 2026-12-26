package org.quesel.core.ui

/** What a row of providers shows of each one; [wire] is stored. */
enum class ProviderLook(val wire: String) {
    BOTH("both"),
    ICON("icon"),
    NAME("name"),
    ;

    companion object {
        fun of(wire: String?): ProviderLook? = entries.firstOrNull { it.wire == wire }

        /** The looks set for single providers, one "provider=look" a line; what is not understood is left out. */
        fun parse(stored: String): Map<String, ProviderLook> = stored.lineSequence().mapNotNull { line ->
            val key = line.substringBefore('=', "")
            if (key.isEmpty()) null else of(line.substringAfter('='))?.let { key to it }
        }.toMap()

        fun store(looks: Map<String, ProviderLook>): String =
            looks.filterKeys { '=' !in it && '\n' !in it }.entries.joinToString("\n") { (key, look) -> "$key=${look.wire}" }
    }
}
