package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchMatchTest {
    @Test
    fun theExactNameComesBeforeAPassingMention() {
        val rows = listOf("Service, models and quick setup", "Quick setup guide", "Quick setup", "Setup made quick", "Overlay")
        val m = SearchMatch(" quick  Setup ")
        assertEquals(listOf("Quick setup", "Quick setup guide", "Service, models and quick setup", "Setup made quick", "Overlay"), rows.sortedBy(m::rank))
        assertTrue(m.matches(SearchMatch.fold("The Setup,\nquick")))
        assertFalse(m.matches(SearchMatch.fold("Quick")))
    }

    @Test
    fun aChoiceOfASettingExplainsWhyItWasFound() {
        val m = SearchMatch("lens")
        assertEquals("Google Lens", m.named(listOf("Bing", "Google Lens", "The lens of another service")))
        assertNull(m.named(listOf("Bing")))
        assertTrue(SearchMatch("  ").isEmpty)
    }
}
