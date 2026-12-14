package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PullActionTest {
    @Test fun `known values round-trip`() {
        assertEquals(PullAction.HIDE_CONTROLS, PullAction.of("hide"))
        assertEquals(PullAction.OPEN_PANEL, PullAction.of("panel"))
    }

    @Test fun `an unknown or missing value is not a known action`() {
        assertNull(PullAction.of("open"))
        assertNull(PullAction.of(""))
        assertNull(PullAction.of(null))
    }
}
