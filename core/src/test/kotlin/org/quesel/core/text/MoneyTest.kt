package org.quesel.core.text

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyTest {
    private fun one(text: String, country: String = "US"): FoundMoney {
        val found = Money.find(text, country)
        assertEquals("one amount in: $text", 1, found.size)
        return found[0]
    }

    @Test
    fun symbolPrefix() {
        val m = one("Coffee €12.50")
        assertEquals("EUR", m.currency)
        assertEquals(BigDecimal("12.50"), m.amount)
        assertEquals("€12.50", m.text)
    }

    @Test
    fun symbolSuffixWithSpaceGroupedThousands() {
        val m = one("Razem 1 234,56 zł")
        assertEquals("PLN", m.currency)
        assertEquals(BigDecimal("1234.56"), m.amount)
        assertEquals("1 234,56 zł", m.text)
    }

    @Test
    fun isoCodeBeforeAndAfter() {
        val before = one("USD 40")
        assertEquals("USD", before.currency)
        assertEquals(BigDecimal("40"), before.amount)
        val after = one("Total 12.50 EUR")
        assertEquals("EUR", after.currency)
        assertEquals(BigDecimal("12.50"), after.amount)
    }

    @Test
    fun aCodeNextToAnAmbiguousSymbolDecides() {
        val dollars = one("Now $40 CAD", "US")
        assertEquals("CAD", dollars.currency)
        assertEquals(BigDecimal("40"), dollars.amount)
        assertEquals("CNY", one("¥199 CNY", "US").currency)
        assertEquals("$40", one("$40 USD", "US").text)
        // Two prices side by side stay two prices.
        assertEquals(listOf("USD", "EUR"), Money.find("$5 EUR 10", "US").map { it.currency })
    }

    @Test
    fun fiveDollars() {
        val m = one("Only $5 today")
        assertEquals("USD", m.currency)
        assertEquals(BigDecimal("5"), m.amount)
    }

    @Test
    fun apostropheGroupedThousands() {
        val prefix = one("Total: CHF 1'234.50")
        assertEquals("CHF", prefix.currency)
        assertEquals(BigDecimal("1234.50"), prefix.amount)
        assertEquals("CHF 1'234.50", prefix.text)
        val suffix = one("1'234.50 CHF")
        assertEquals("CHF", suffix.currency)
        assertEquals(BigDecimal("1234.50"), suffix.amount)
        assertEquals("1'234.50 CHF", suffix.text)
    }

    @Test
    fun ambiguousSymbolsUseTheDeviceCountry() {
        assertEquals("DKK", one("Billet 40 kr", "DK").currency)
        assertEquals("NOK", one("Billet 40 kr", "NO").currency)
        assertEquals("CAD", one("Only $12.50", "CA").currency)
        assertEquals("CNY", one("¥40", "CN").currency)
    }

    @Test
    fun groupingAndDecimals() {
        assertEquals(BigDecimal("1234.56"), Money.parseAmount("1,234.56"))
        assertEquals(BigDecimal("1234.56"), Money.parseAmount("1 234,56"))
        assertEquals(BigDecimal("1234"), Money.parseAmount("1.234"))
        assertEquals(BigDecimal("12.5"), Money.parseAmount("12,5"))
        assertEquals(BigDecimal("0.99"), Money.parseAmount("0.99"))
    }

    @Test
    fun plainNumbersAndVersionsAreNotMoney() {
        assertTrue(Money.find("Quesel 0.1.1 released in 2026", "US").isEmpty())
        assertTrue(Money.find("Call 1234567", "US").isEmpty())
    }

    @Test
    fun decimalUsesCurrencyDigits() {
        assertEquals("12.50", Money.decimal(BigDecimal("12.5"), "EUR"))
        assertEquals("100", Money.decimal(BigDecimal("100"), "JPY"))
    }
}
