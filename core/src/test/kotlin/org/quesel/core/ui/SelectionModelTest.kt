package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionModelTest {
    @Test fun `removing before the active one shifts it left`() {
        assertEquals(1, SelectionModel.activeAfterRemove(active = 2, removed = 0, size = 4))
    }

    @Test fun `removing the active one keeps the same position unless it was last`() {
        assertEquals(1, SelectionModel.activeAfterRemove(active = 1, removed = 1, size = 3))
        assertEquals(2, SelectionModel.activeAfterRemove(active = 3, removed = 3, size = 3))
    }

    @Test fun `removing after the active one leaves it`() {
        assertEquals(0, SelectionModel.activeAfterRemove(active = 0, removed = 2, size = 4))
    }

    @Test fun `removing the last area clears the active index`() {
        assertEquals(-1, SelectionModel.activeAfterRemove(active = 0, removed = 0, size = 0))
    }
}
