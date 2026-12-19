package org.quesel.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatSitesTimeoutTest {
    @Test
    fun timeoutNamesTheStageTheHandOverStalledAt() {
        assertEquals("no-box", ChatSites.timeoutState("waiting"))
        assertEquals("no-upload", ChatSites.timeoutState("uploading"))
        assertEquals("no-attach", ChatSites.timeoutState("attaching"))
        assertEquals("not-ready", ChatSites.timeoutState("filled"))
        assertEquals("no-box", ChatSites.timeoutState("null"))
    }
}
