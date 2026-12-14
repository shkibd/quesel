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

    @Test fun `the last on area cannot be turned off`() {
        assertEquals(false, SelectionModel.canTurnOff(listOf(true, false), 0))
        assertEquals(true, SelectionModel.canTurnOff(listOf(true, true), 0))
        assertEquals(false, SelectionModel.canTurnOff(listOf(false, true), 1))
        assertEquals(true, SelectionModel.canTurnOff(listOf(true, false), 1))
    }

    @Test fun `areas before and after the active one keep their side`() {
        assertEquals(SelectionModel.AreaSlot.ACTIVE, SelectionModel.areaSlot(index = 1, active = 1, on = true))
        assertEquals(SelectionModel.AreaSlot.BEFORE, SelectionModel.areaSlot(index = 0, active = 1, on = true))
        assertEquals(SelectionModel.AreaSlot.AFTER, SelectionModel.areaSlot(index = 2, active = 1, on = true))
        assertEquals(SelectionModel.AreaSlot.OFF, SelectionModel.areaSlot(index = 2, active = 1, on = false))
    }
}
