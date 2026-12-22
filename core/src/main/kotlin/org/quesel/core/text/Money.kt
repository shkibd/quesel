package org.quesel.core.text

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Currency
import java.util.Locale

/** A currency amount found in text: [text] as written, the value and its ISO 4217 code. */
class FoundMoney(val text: String, val amount: BigDecimal, val currency: String, val start: Int, val end: Int)

/**
 * Finds currency amounts written with a symbol or an ISO code, in the forms prices usually take
 * on screen: "€12.50", "$5", "12,50 €", "1 234,56 zł", "USD 40", "40 EUR". The number is read
 * locale-agnostically: the last dot or comma is a decimal separator when one or two digits follow
 * it, otherwise every separator groups thousands.
 */
object Money {
    private val SYMBOLS = linkedMapOf(
        "US$" to "USD", "C$" to "CAD", "A$" to "AUD", "NZ$" to "NZD", "HK$" to "HKD", "S$" to "SGD",
        "R$" to "BRL", "€" to "EUR", "$" to "USD", "£" to "GBP", "¥" to "JPY", "₹" to "INR",
        "₽" to "RUB", "₩" to "KRW", "₪" to "ILS", "₺" to "TRY", "zł" to "PLN", "Kč" to "CZK",
        "kr" to "SEK", "CHF" to "CHF",
    )
    private val CODES = listOf(
        "USD", "EUR", "GBP", "JPY", "PLN", "CHF", "CAD", "AUD", "CNY", "INR", "BRL", "SEK",
        "NOK", "DKK", "CZK", "HUF", "RON", "TRY", "NZD", "SGD", "HKD", "ZAR", "MXN", "RUB",
        "KRW", "ILS", "THB", "IDR", "MYR", "PHP", "VND", "UAH",
    )

    // Digits with either space- or apostrophe-grouped thousands ("1 234,56", "1'234.56") or
    // separator-grouped thousands ("1,234.56"), optionally with one or two decimal digits.
    private const val NUMBER =
        """(?:\d{1,3}(?:[ \u00A0\u202F'’]\d{3})+(?:[.,]\d{1,2})?|\d{1,3}(?:[.,]\d{3})+(?:[.,]\d{1,2})?|\d+(?:[.,]\d{1,2})?)"""

    private val symbolAlt = SYMBOLS.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
    private val codeAlt = CODES.sortedByDescending { it.length }.joinToString("|")

    private val symbolPrefix = Regex("""(?<![\p{L}\d])($symbolAlt)\s?($NUMBER)(?![\d])""")
    private val symbolSuffix = Regex("""(?<![\d])($NUMBER)\s?($symbolAlt)(?![\p{L}\d])""")
    private val codePrefix = Regex("""(?<![\p{L}\d])($codeAlt)\s?($NUMBER)(?![\d])""")
    private val codeSuffix = Regex("""(?<![\d])($NUMBER)\s?($codeAlt)(?![\p{L}\d])""")

    /**
     * Amounts in [text]. Ambiguous symbols (`kr`, `$`, `¥`) resolve by [country], an ISO 3166
     * country code, so "40 kr" is DKK on a Danish phone rather than SEK.
     */
    fun find(text: String, country: String = Locale.getDefault().country): List<FoundMoney> {
        val out = ArrayList<FoundMoney>()
        val guessed = HashSet<FoundMoney>()
        fun add(start: Int, end: Int, raw: String, currency: String, guess: Boolean = false, named: Boolean = false) {
            val amount = parseAmount(raw) ?: return
            // The same amount can match both a longer symbol ("US$") and its tail ("$").
            if (out.any { it.currency == currency && it.start < end && start < it.end }) return
            // "$40 CAD" names its currency: the guess from the bare symbol goes.
            if (named) out.removeAll { it in guessed && it.start < end && start < it.end }
            val found = FoundMoney(text.substring(start, end), amount, currency, start, end)
            if (guess) guessed += found
            out += found
        }
        fun bySymbol(m: MatchResult, raw: String, symbol: String) =
            add(m.range.first, m.range.last + 1, raw, currency(symbol, country), guess = symbol in AMBIGUOUS)
        for (m in symbolPrefix.findAll(text)) bySymbol(m, m.groupValues[2], m.groupValues[1])
        for (m in symbolSuffix.findAll(text)) bySymbol(m, m.groupValues[1], m.groupValues[2])
        for (m in codePrefix.findAll(text)) add(m.range.first, m.range.last + 1, m.groupValues[2], m.groupValues[1], named = true)
        for (m in codeSuffix.findAll(text)) add(m.range.first, m.range.last + 1, m.groupValues[1], m.groupValues[2], named = true)
        return out.sortedBy { it.start }
    }

    private val AMBIGUOUS = setOf("kr", "$", "¥")

    /** The [AMBIGUOUS] symbols are used by several currencies; the device's country picks one. */
    private fun currency(symbol: String, country: String): String = when (symbol) {
        "kr" -> when (country) { "NO" -> "NOK"; "DK" -> "DKK"; "IS" -> "ISK"; else -> "SEK" }
        "$" -> when (country) { "CA" -> "CAD"; "AU" -> "AUD"; "NZ" -> "NZD"; "HK" -> "HKD"; "SG" -> "SGD"; else -> "USD" }
        "¥" -> if (country == "CN") "CNY" else "JPY"
        else -> SYMBOLS.getValue(symbol)
    }

    /**
     * "1 234,56" → 1234.56, "1,234.56" → 1234.56, "12.50" → 12.50, "1.234" → 1234. Returns null
     * when there is no number at all.
     */
    fun parseAmount(raw: String): BigDecimal? {
        val s = raw.replace("\u00A0", "").replace("\u202F", "").replace(" ", "")
            .replace("'", "").replace("’", "")
        if (s.isEmpty()) return null
        val seps = s.indices.filter { s[it] == ',' || s[it] == '.' }
        if (seps.isEmpty()) return s.toBigDecimalOrNull()
        val last = seps.last()
        val after = s.length - last - 1
        var decimal = -1
        // A short tail is the decimal part, the rest group thousands.
        if (after in 1..2) decimal = last
        val digits = s.filterIndexed { i, _ -> i != decimal && s[i] != ',' && s[i] != '.' }
        if (digits.isEmpty()) return null
        val value = if (decimal >= 0) {
            val whole = s.substring(0, decimal).filter { it.isDigit() }
            val fraction = s.substring(decimal + 1).filter { it.isDigit() }
            if (whole.isEmpty() && fraction.isEmpty()) return null
            (whole.ifEmpty { "0" }) + "." + fraction
        } else digits
        return value.toBigDecimalOrNull()
    }

    /** [amount] with the currency's usual number of decimals and no grouping: "12.50". */
    fun decimal(amount: BigDecimal, currency: String): String {
        val digits = runCatching { Currency.getInstance(currency).defaultFractionDigits }.getOrDefault(2).coerceAtLeast(0)
        return amount.setScale(digits, RoundingMode.HALF_UP).toPlainString()
    }
}
