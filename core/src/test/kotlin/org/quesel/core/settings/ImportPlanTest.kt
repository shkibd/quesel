package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportPlanTest {
    @Test
    fun safePassKeepsOnlyTheKeysThatNeedNoConsent() {
        val values = linkedMapOf<String, Any>(
            "theme_mode" to "dark",
            "libre_url" to "https://translate.example.org",
            "trig_1_mode" to "text",
            "trig_1_edge" to "top",
        )
        val plan = SettingsImport.plan(values, withSensitive = false, fileHasAfterSelect = true)
        assertEquals(listOf("theme_mode", "trig_1_edge"), plan.writes.map { it.key })
        assertEquals(2, plan.applied)
        assertFalse(plan.removeAfterSelect)
    }

    @Test
    fun applyAllKeepsEveryValueInFileOrder() {
        val values = linkedMapOf<String, Any>(
            "theme_mode" to "dark",
            "libre_url" to "https://translate.example.org",
            "trig_1_mode" to "text",
        )
        val plan = SettingsImport.plan(values, withSensitive = true, fileHasAfterSelect = true)
        assertEquals(listOf("theme_mode", "libre_url", "trig_1_mode"), plan.writes.map { it.key })
        assertEquals("https://translate.example.org", plan.writes[1].value)
        assertEquals(3, plan.applied)
    }

    @Test
    fun storedAfterSelectIsRemovedOnlyWhenTheLegacyPairArrivesWithoutIt() {
        val legacy = mapOf<String, Any>("auto_image_search" to false)
        assertTrue(SettingsImport.plan(legacy, withSensitive = true, fileHasAfterSelect = false).removeAfterSelect)
        assertFalse(SettingsImport.plan(legacy, withSensitive = true, fileHasAfterSelect = true).removeAfterSelect)
        // A "Skip these" import leaves the user's current after-selection choice untouched.
        assertFalse(SettingsImport.plan(legacy, withSensitive = false, fileHasAfterSelect = false).removeAfterSelect)
    }

    @Test
    fun filesWithoutTheLegacyPairNeverRemoveTheStoredChoice() {
        val plan = SettingsImport.plan(mapOf("theme_mode" to "light"), withSensitive = true, fileHasAfterSelect = false)
        assertFalse(plan.removeAfterSelect)
        assertTrue(plan.writes.isNotEmpty())
    }
}
