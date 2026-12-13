package org.quesel.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsentTicketTest {
    private val first = Any()
    private val second = Any()

    @Test
    fun aTicketIsUsedOnce() {
        val ticket = ConsentTicket()
        ticket.issue("google", first)
        assertTrue(ticket.consume("google", first))
        assertFalse(ticket.consume("google", first))
    }

    @Test
    fun anotherProviderCannotUseTheTicket() {
        val ticket = ConsentTicket()
        ticket.issue("google", first)
        assertFalse(ticket.consume("bing", first))
        assertFalse(ticket.consume("google", first))
    }

    @Test
    fun anotherSelectionCannotUseTheTicket() {
        val ticket = ConsentTicket()
        ticket.issue("google", first)
        assertFalse(ticket.consume("google", second))
        assertFalse(ticket.consume("google", first))
    }

    @Test
    fun clearDropsTheTicket() {
        val ticket = ConsentTicket()
        ticket.issue("google", first)
        ticket.clear()
        assertFalse(ticket.consume("google", first))
    }

    @Test
    fun aWholeScreenSearchIsItsOwnSelection() {
        val ticket = ConsentTicket()
        ticket.issue("google", null)
        assertTrue(ticket.consume("google", null))
        assertFalse(ticket.consume("google", null))
    }
}
