package org.quesel.core.text

/**
 * Text a translator should pass through unchanged: numbers, prices, times, symbols, links and
 * e-mail addresses. A link includes a bare host with a port or path, as a browser's address bar
 * shows it.
 */
object Untranslatable {
    // Possessive quantifiers and at most 16 labels: a 10 kB OCR line of dots and dashes must not
    // recurse the regex engine, and no real host name has that many labels.
    private val link = Regex("""\s*(https?://\S+|www\.\S+|\S+@\S+\.\S+|[\w-]++(?:\.[\w-]++){1,16}+(?::\d++)?/\S*|[\w-]++(?:\.[\w-]++){1,16}+:\d++)\s*""")

    fun isLink(text: String): Boolean = link.matches(text)

    /** Pure punctuation and digits never reach the regex. */
    fun keep(text: String): Boolean = text.none { it.isLetter() } || isLink(text)
}
