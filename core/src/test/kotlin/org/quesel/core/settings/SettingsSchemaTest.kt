package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSchemaTest {
    private val types = mapOf("triggers" to SettingType.STRING, "idle_unload" to SettingType.INT, "theme_mode" to SettingType.STRING,
        "history_on" to SettingType.BOOLEAN, "ocr_scripts" to SettingType.STRING_SET)
    private val allowed = mapOf("theme_mode" to setOf("system", "light", "dark"))
    private val ranges = mapOf("idle_unload" to 5..600)

    private fun keep(vararg values: Pair<String, Any>): Map<String, Any> =
        SettingsSchema.validate(mapOf(*values), types, allowed, ranges)

    @Test
    fun triggerSlidersKeepTheirLimitsAndDropValuesOutside() {
        for ((name, range) in listOf("length" to 10..100, "thickness" to 8..64, "offset" to -50..50, "hold" to 150..1500)) {
            val key = "trig_1_$name"
            assertEquals("$key min", 1, keep(key to range.first).size)
            assertEquals("$key max", 1, keep(key to range.last).size)
            assertTrue("$key below", keep(key to range.first - 1).isEmpty())
            assertTrue("$key above", keep(key to range.last + 1).isEmpty())
        }
    }

    @Test
    fun triggerValuesMustBeOneOfTheOfferedChoices() {
        assertEquals(1, keep("trig_1_gesture" to "double").size)
        assertTrue(keep("trig_1_gesture" to "triple").isEmpty())
        assertTrue(keep("trig_1_edge" to "middle").isEmpty())
        assertTrue(keep("trig_1_mode" to "anything").isEmpty())
    }

    @Test
    fun wrongTypesAreSkipped() {
        assertTrue(keep("trig_1_length" to "54").isEmpty())
        assertTrue(keep("history_on" to 1).isEmpty())
        assertTrue(keep("idle_unload" to "60").isEmpty())
        assertTrue(keep("theme_mode" to 3).isEmpty())
    }

    @Test
    fun unknownKeysAndCountersAreSkipped() {
        assertTrue(keep("not_a_setting" to "x").isEmpty())
        assertTrue(keep("stat_sent" to 42).isEmpty())
        assertTrue(keep("trig_1_unknown" to 1).isEmpty())
    }

    @Test
    fun listChoicesAndSliderRangesAreEnforced() {
        assertEquals(1, keep("theme_mode" to "dark").size)
        assertTrue(keep("theme_mode" to "purple").isEmpty())
        assertEquals(1, keep("idle_unload" to 5).size)
        assertEquals(1, keep("idle_unload" to 600).size)
        assertTrue(keep("idle_unload" to 4).isEmpty())
        assertTrue(keep("idle_unload" to 601).isEmpty())
    }

    @Test
    fun arraysBecomeStringSets() {
        val out = keep("ocr_scripts" to setOf("latin", "cyrillic"))
        assertEquals(setOf("latin", "cyrillic"), out["ocr_scripts"])
    }

    @Test
    fun defaultTargetLanguageFallsBackToEnglishWhenNotOffered() {
        val offered = setOf("en", "de", "pl")
        assertEquals("de", SettingsSchema.defaultTargetLanguage("de", offered))
        assertEquals("en", SettingsSchema.defaultTargetLanguage("nb", offered))
        assertEquals("en", SettingsSchema.defaultTargetLanguage("", offered))
    }

    @Test
    fun storedTargetLanguageIsRepairedAgainstTheOfferedList() {
        val offered = setOf("en", "de", "pl")
        assertEquals("de", SettingsSchema.repairTargetLanguage("de", offered, "fr"))
        assertEquals("en", SettingsSchema.repairTargetLanguage("pt", offered, "fr"))
        assertEquals("fr", SettingsSchema.repairTargetLanguage("pt", offered + "fr", "fr"))
        assertEquals("en", SettingsSchema.repairTargetLanguage(null, offered, ""))
    }

    @Test
    fun formFieldNamesCannotBreakTheMultipartHeader() {
        assertTrue(SettingsSchema.isSafeFormField("image"))
        assertTrue(SettingsSchema.isSafeFormField("file[]"))
        assertTrue(SettingsSchema.isSafeFormField("a-b_c.d"))
        for (bad in listOf("", "a b", "a\r\nX-Evil: 1", "a\"b", "a\\b", "x".repeat(65))) {
            assertFalse("accepted '$bad'", SettingsSchema.isSafeFormField(bad))
        }
        assertEquals("image", SettingsSchema.formFieldName("a b"))
        assertEquals("image", SettingsSchema.formFieldName(""))
        assertEquals("file[]", SettingsSchema.formFieldName("file[]"))
    }
}
