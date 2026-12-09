package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LensLayoutTest {
    @Test fun `narrow is inclusive at the threshold`() {
        assertEquals(true, LensLayout.narrow(320))
        assertEquals(true, LensLayout.narrow(340))
        assertEquals(false, LensLayout.narrow(341))
    }

    @Test fun `bar label shortens only on narrow screens`() {
        assertEquals("EN", LensLayout.barLanguageLabel(null, "en-US", narrow = true))
        assertEquals("Auto → EN", LensLayout.barLanguageLabel(null, "en", narrow = false))
    }

    @Test fun `language label names a fixed source`() {
        assertEquals("DE → EN", LensLayout.languageLabel("de", "en"))
    }

    @Test fun `panel top follows the sheet state`() {
        assertEquals(1000, LensLayout.panelTop(SheetEdge.HIDDEN, 1000, 0.55f, 24, 140))
        assertEquals(860, LensLayout.panelTop(SheetEdge.COLLAPSED, 1000, 0.55f, 24, 140))
        assertEquals(450, LensLayout.panelTop(SheetEdge.HALF, 1000, 0.55f, 24, 140))
        assertEquals(24, LensLayout.panelTop(SheetEdge.EXPANDED, 1000, 0.55f, 24, 140))
    }
}
