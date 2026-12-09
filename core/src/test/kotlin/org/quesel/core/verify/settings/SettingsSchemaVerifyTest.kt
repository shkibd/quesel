package org.quesel.core.verify.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.settings.SettingType
import org.quesel.core.settings.SettingsSchema

/**
 * Independent verification of the settings import schema (review findings 3, 36, 41 and the
 * "secret keys are never imported" rule). The failing tests are the defect evidence, not a
 * mistake in the test: the import schema is the only pure gate [org.quesel.SettingsFile] uses.
 */
class SettingsSchemaVerifyTest {
    /** The XML pages + hard-coded keys, as SettingsFile.knownTypes builds them. */
    private val types = mapOf(
        "theme_mode" to SettingType.STRING, "theme_color" to SettingType.STRING, "history_on" to SettingType.BOOLEAN, "history_thumbs" to SettingType.BOOLEAN,
        "history_days" to SettingType.STRING, "ocr_scripts" to SettingType.STRING_SET, "ocr_speed" to SettingType.STRING, "accel" to SettingType.STRING,
        "threads" to SettingType.STRING, "idle_unload" to SettingType.INT, "bubble_size" to SettingType.INT, "bubble_opacity" to SettingType.INT,
        "cache_minutes" to SettingType.INT, "image_max_side" to SettingType.INT, "image_quality" to SettingType.INT,
        "text_custom_url" to SettingType.STRING, "searx_url" to SettingType.STRING, "image_custom_url" to SettingType.STRING,
        "libre_url" to SettingType.STRING, "ms_region" to SettingType.STRING, "web_block_urls" to SettingType.STRING, "web_block_extra" to SettingType.STRING,
        "action_order" to SettingType.STRING, "chat_order" to SettingType.STRING, "image_order" to SettingType.STRING, "triggers" to SettingType.STRING,
        "ai_endpoints" to SettingType.STRING, "ai_url" to SettingType.STRING, "ai_model" to SettingType.STRING, "chat_site" to SettingType.STRING,
        "secret_deepl_key" to SettingType.STRING, "secret_libre_key" to SettingType.STRING,
        "secret_google_key" to SettingType.STRING, "secret_ms_key" to SettingType.STRING,
    )
    private val allowed = mapOf(
        "theme_mode" to setOf("system", "light", "dark"),
        "ocr_speed" to setOf("fast", "balanced", "accurate"),
        "accel" to setOf("cpu", "xnnpack", "nnapi"),
        "threads" to setOf("0", "1", "2", "4"),
    )
    private val ranges = mapOf(
        "idle_unload" to 5..600, "bubble_size" to 40..80, "bubble_opacity" to 25..100,
        "cache_minutes" to 0..240, "image_max_side" to 256..2048, "image_quality" to 40..95,
    )

    private fun keep(vararg values: Pair<String, Any>): Map<String, Any> =
        SettingsSchema.validate(mapOf(*values), types, allowed, ranges)

    @Test
    fun triggerSlidersUseTheRangesOfTriggerFragment() {
        // TriggerFragment builds: length 10..100, thickness 8..64, offset -50..50, hold 150..1500.
        for ((name, range) in listOf(
            "length" to 10..100, "thickness" to 8..64, "offset" to -50..50, "hold" to 150..1500,
        )) {
            val key = "trig_1_$name"
            assertEquals("$key min kept", 1, keep(key to range.first).size)
            assertEquals("$key max kept", 1, keep(key to range.last).size)
            assertTrue("$key below min dropped", keep(key to range.first - 1).isEmpty())
            assertTrue("$key above max dropped", keep(key to range.last + 1).isEmpty())
        }
        assertTrue("the review's 100000 is dropped", keep("trig_1_length" to 100000).isEmpty())
    }

    @Test
    fun triggerChoiceValuesFromTheBaseAppAreStillAccepted() {
        for (v in listOf("bottom", "top", "left", "right")) assertEquals(1, keep("trig_2_edge" to v).size)
        for (v in listOf("hold", "double", "swipe")) assertEquals(1, keep("trig_2_gesture" to v).size)
        for (v in listOf("hold", "release")) assertEquals(1, keep("trig_2_open" to v).size)
        for (v in listOf("default", "select", "text", "translate")) assertEquals(1, keep("trig_2_mode" to v).size)
        assertTrue(keep("trig_2_gesture" to "triple").isEmpty())
        assertTrue(keep("trig_2_edge" to "middle").isEmpty())
    }

    @Test
    fun wrongTypesAreRejected() {
        assertTrue(keep("trig_1_length" to "54").isEmpty())
        assertTrue(keep("history_on" to 1).isEmpty())
        assertTrue(keep("theme_mode" to 3).isEmpty())
        assertTrue(keep("ocr_scripts" to "latin").isEmpty()) // a string where a string set is stored
    }

    @Test
    fun baseExportKeysKeepTheirMeaning() {
        assertEquals("dark", keep("theme_mode" to "dark")["theme_mode"])
        assertEquals(56, keep("bubble_size" to 56)["bubble_size"])
        assertEquals(setOf("latin", "cyrillic"), keep("ocr_scripts" to setOf("latin", "cyrillic"))["ocr_scripts"])
        assertEquals("https://searx.example.org", keep("searx_url" to "https://searx.example.org")["searx_url"])
        assertEquals("text,translate,image", keep("action_order" to "text,translate,image")["action_order"])
    }

    @Test
    fun unknownKeysAndTrafficCountersAreRejected() {
        assertTrue(keep("not_a_setting" to "x").isEmpty())
        assertTrue(keep("stat_sent" to 42).isEmpty())
        assertTrue(keep("trig_1_unknown" to 1).isEmpty())
    }

    @Test
    fun defaultTargetLanguageFallsBackToEnglish() {
        val offered = setOf("en", "de", "pl")
        assertEquals("de", SettingsSchema.defaultTargetLanguage("de", offered))
        assertEquals("en", SettingsSchema.defaultTargetLanguage("nb", offered))
        assertEquals("en", SettingsSchema.defaultTargetLanguage("", offered))
    }

    @Test
    fun secretKeysMustNeverSurviveTheImportSchema() {
        // The brief: the secret keys are never imported. SettingsFile passes the XML keys
        // (including secret_*) as known types; nothing else filters them before importJson
        // writes them into the default SharedPreferences, and exportJson then exports them.
        assertTrue(
            "secret_deepl_key must be dropped by the import schema",
            keep("secret_deepl_key" to "sk-planted-plaintext").isEmpty(),
        )
    }

    @Test
    fun derivedBlocklistCountersMustNotBeImported() {
        // Review 41: blocklist_hosts_* are derived counters, rewritten on the next update.
        // exportJson skips them now, but a base-exported file still carries them and
        // SettingsFile.knownTypes treats a key already in Prefs.sp.all as known (SettingType.INT).
        val withCounter = HashMap(types)
        withCounter["blocklist_hosts_example.txt"] = SettingType.INT
        assertTrue(
            "blocklist_hosts_example.txt must be dropped by the import schema",
            SettingsSchema.validate(mapOf("blocklist_hosts_example.txt" to 99), withCounter).isEmpty(),
        )
    }
}
