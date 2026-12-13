package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSchemaTest {
    private val types = mapOf("triggers" to SettingType.STRING, "idle_unload" to SettingType.INT, "theme_mode" to SettingType.STRING,
        "history_on" to SettingType.BOOLEAN, "ocr_scripts" to SettingType.STRING_SET)
    private val allowed = mapOf("theme_mode" to setOf("system", "light", "dark"))
    private val ranges = mapOf("idle_unload" to 5..600)

    private fun keep(vararg values: Pair<String, Any>): Map<String, Any> =
        SettingsSchema.validate(mapOf(*values), types, allowed, ranges)

    /** A key with no range, so the Int bounds themselves are what the test checks. */
    private val numberTypes = mapOf("plain_int" to SettingType.INT, "cache_minutes" to SettingType.INT)
    private val numberRanges = mapOf("cache_minutes" to 1..1440)

    private fun keepNumber(key: String, value: Any): Any? =
        SettingsSchema.validate(mapOf(key to value), numberTypes, ranges = numberRanges)[key]

    @Test
    fun aCleanInstallKeepsTheKeysOnlyTheCodeWrites() {
        // A fresh install stores nothing, and these three keys are set from code (the exclusions
        // picker, the dragged bubble) or are not on any page: without the central table the
        // import has no type for them and silently drops the restored values.
        val fresh = SettingsSchema.validate(
            mapOf("edge_excluded" to "com.example.one,com.example.two", "bubble_side" to "left", "bubble_pos" to 23),
            emptyMap(),
        )
        assertEquals("com.example.one,com.example.two", fresh["edge_excluded"])
        assertEquals("left", fresh["bubble_side"])
        assertEquals(23, fresh["bubble_pos"])
    }

    @Test
    fun theOnlineSwitchTravelsAndAsksFirst() {
        // The owner's choice (review 5, B05): the overlay's On device / Online switch is part of
        // a backup, and as a setting that decides where data goes it needs the user's consent.
        assertEquals(true, SettingsSchema.validate(mapOf("source_online" to true), emptyMap())["source_online"])
        assertNull(SettingsSchema.validate(mapOf("source_online" to "yes"), emptyMap())["source_online"])
        assertTrue(SettingsSensitivity.isSensitive("source_online"))
    }

    @Test
    fun codeWrittenValuesAreKeptToTheirRealChoicesAndRange() {
        assertEquals(0, SettingsSchema.validate(mapOf("bubble_pos" to 0), emptyMap())["bubble_pos"])
        assertEquals(100, SettingsSchema.validate(mapOf("bubble_pos" to 100), emptyMap())["bubble_pos"])
        assertNull(SettingsSchema.validate(mapOf("bubble_pos" to 101), emptyMap())["bubble_pos"])
        assertNull(SettingsSchema.validate(mapOf("bubble_pos" to -1), emptyMap())["bubble_pos"])
        assertEquals("right", SettingsSchema.validate(mapOf("bubble_side" to "right"), emptyMap())["bubble_side"])
        assertNull(SettingsSchema.validate(mapOf("bubble_side" to "middle"), emptyMap())["bubble_side"])
        assertEquals(setOf("latin"), SettingsSchema.validate(mapOf("ocr_scripts" to setOf("latin")), emptyMap())["ocr_scripts"])
        assertEquals(60, SettingsSchema.validate(mapOf("idle_unload" to 60), emptyMap())["idle_unload"])
        assertNull(SettingsSchema.validate(mapOf("idle_unload" to 4), emptyMap())["idle_unload"])
    }

    @Test
    fun numbersMustBeFiniteExactAndInsideIntBeforeTheRangeCheck() {
        // Both Int bounds pass the conversion when the setting itself has no range.
        assertEquals(Int.MIN_VALUE, keepNumber("plain_int", Int.MIN_VALUE))
        assertEquals(Int.MAX_VALUE, keepNumber("plain_int", Int.MAX_VALUE))
        assertEquals(Int.MIN_VALUE, keepNumber("plain_int", Int.MIN_VALUE.toLong()))
        assertEquals(Int.MAX_VALUE, keepNumber("plain_int", Int.MAX_VALUE.toLong()))
        assertNull("one past the top bound must not wrap", keepNumber("plain_int", Int.MAX_VALUE + 1L))
        assertNull("one past the bottom bound must not wrap", keepNumber("plain_int", Int.MIN_VALUE - 1L))
        // The old narrowing made these 30 and 400, both inside their ranges.
        assertNull("a wrapped long must be dropped", keepNumber("cache_minutes", 4294967326L))
        assertNull("a fraction must be dropped", keepNumber("cache_minutes", 30.5))
        assertNull("a fraction must be dropped", keepNumber("trig_1_hold", 400.9))
        assertNull("a double outside Int must be dropped", keepNumber("cache_minutes", 1e20))
        // An exactly integral double is the number the file names.
        assertEquals(30, keepNumber("cache_minutes", 30.0))
        assertEquals(400, keepNumber("trig_1_hold", 400.0))
        assertNull(keepNumber("trig_1_hold", Double.NaN))
        assertNull(keepNumber("trig_1_hold", Double.POSITIVE_INFINITY))
        assertNull(keepNumber("trig_1_hold", Double.NEGATIVE_INFINITY))
    }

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
