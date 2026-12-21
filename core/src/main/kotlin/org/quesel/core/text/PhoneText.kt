package org.quesel.core.text

/**
 * Tells phone numbers from the other digit runs a loose phone pattern matches on a screen: dates
 * ("2026-12-21 14:30"), year ranges ("2019 - 2024"), round amounts ("10 000 000") and ISBNs.
 * Digits in groups of three stay a phone number: "601 234 567" is how many countries write one.
 */
object PhoneText {
    private val DATE = Regex("""^(?:\d{4}-\d{1,2}-\d{1,2}|\d{1,2}-\d{1,2}-\d{4})(?!\d)""")
    private val YEARS = Regex("""^(?:19|20)\d\d\s*-\s*(?:19|20)\d\d$""")
    private val ROUND_AMOUNT = Regex("""^\d{1,3}(?: 000){2,}$""")
    private val ISBN_PREFIX = Regex("""^97[89]""")

    fun plausible(match: String): Boolean {
        val text = match.trim()
        val digits = text.count { it.isDigit() }
        if (digits !in 7..15 || '.' in text) return false
        // An international prefix says what it is.
        if (text.startsWith('+')) return true
        return !DATE.containsMatchIn(text) && !YEARS.matches(text) && !ROUND_AMOUNT.matches(text) &&
            !(digits == 13 && ISBN_PREFIX.containsMatchIn(text))
    }
}
