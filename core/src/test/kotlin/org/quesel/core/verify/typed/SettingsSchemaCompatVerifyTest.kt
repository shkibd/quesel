package org.quesel.core.verify.typed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen
import org.quesel.core.settings.SettingType
import org.quesel.core.settings.SettingsSchema

/**
 * Independent verification of review finding 34 and of settings import compatibility: the base
 * (42b0255) schema used bare chars ('b', 'i', 's', 'S'); the head uses [SettingType]. The base
 * functions are copied here and run next to the head ones on the same inputs, so a changed type
 * or an accepted value that is now rejected fails.
 */
class SettingsSchemaCompatVerifyTest {

    // ---------------------------------------------------------------- base schema, copied

    private val baseTriggerTypes = mapOf(
        "enabled" to 'b', "visible" to 'b', "passthrough" to 'b', "haptic" to 'b',
        "length" to 'i', "thickness" to 'i', "offset" to 'i', "hold" to 'i',
        "edge" to 's', "gesture" to 's', "open" to 's', "mode" to 's',
    )
    private val baseTriggerValues = mapOf(
        "edge" to setOf("bottom", "top", "left", "right"),
        "gesture" to setOf("hold", "double", "swipe"),
        "open" to setOf("hold", "release"),
        "mode" to setOf("default", "select", "text", "translate"),
    )
    private val baseTriggerRanges = mapOf(
        "length" to 10..100, "thickness" to 8..64, "offset" to -50..50, "hold" to 150..1500,
    )

    private fun baseTriggerType(key: String): Char? =
        if (!key.startsWith("trig_")) null else baseTriggerTypes[key.substringAfterLast('_')]
    private fun baseTriggerValues(key: String): Set<String>? =
        if (!key.startsWith("trig_")) null else baseTriggerValues[key.substringAfterLast('_')]
    private fun baseTriggerRange(key: String): IntRange? =
        if (!key.startsWith("trig_")) null else baseTriggerRanges[key.substringAfterLast('_')]

    private fun charToType(c: Char?): SettingType? = when (c) {
        'b' -> SettingType.BOOLEAN
        'i' -> SettingType.INT
        's' -> SettingType.STRING
        'S' -> SettingType.STRING_SET
        else -> null
    }

    private fun baseTypeOf(value: Any): Char? = when (value) {
        is Boolean -> 'b'
        is Int, is Long, is Double -> 'i'
        is String -> 's'
        is Set<*> -> 'S'
        else -> null
    }

    /** Base SettingsSchema.validate, copied. */
    private fun baseValidate(
        values: Map<String, Any>,
        types: Map<String, Char>,
        allowed: Map<String, Set<String>> = emptyMap(),
        ranges: Map<String, IntRange> = emptyMap(),
    ): Map<String, Any> {
        val out = LinkedHashMap<String, Any>()
        for ((key, raw) in values) {
            if (key.startsWith("stat_") || key.startsWith("blocklist_hosts_") || key.startsWith("secret_")) continue
            val value: Any = when (raw) {
                is Boolean, is String -> raw
                is Int, is Long, is Double -> (raw as Number).toInt()
                is Set<*> -> raw.map { it.toString() }.toSet()
                else -> continue
            }
            val want = types[key] ?: baseTriggerType(key) ?: continue
            if (baseTypeOf(value) != want) continue
            if (value is String) {
                val choices = allowed[key] ?: baseTriggerValues(key)
                if (choices != null && value !in choices) continue
            }
            if (value is Int) {
                val range = ranges[key] ?: baseTriggerRange(key)
                if (range != null && value !in range) continue
            }
            out[key] = value
        }
        return out
    }

    /** The head SettingsSchema.validate, with the head's trigger rules. */
    private fun headValidate(
        values: Map<String, Any>,
        types: Map<String, SettingType>,
        allowed: Map<String, Set<String>> = emptyMap(),
        ranges: Map<String, IntRange> = emptyMap(),
    ) = SettingsSchema.validate(values, types, allowed, ranges)

    private val headTypes = mapOf(
        "theme_mode" to SettingType.STRING, "history_on" to SettingType.BOOLEAN,
        "idle_unload" to SettingType.INT, "ocr_scripts" to SettingType.STRING_SET,
        "triggers" to SettingType.STRING,
    )
    private val baseTypes = mapOf(
        "theme_mode" to 's', "history_on" to 'b',
        "idle_unload" to 'i', "ocr_scripts" to 'S',
        "triggers" to 's',
    )
    private val allowed = mapOf("theme_mode" to setOf("system", "light", "dark"))
    private val ranges = mapOf("idle_unload" to 5..600)

    @Test
    fun typeOfMapsTheSameJvmValues() {
        val values = listOf<Any>(
            true, false, 0, 7, 7L, 7.5, "x", "", setOf("a"), listOf("a"), Float.NaN, Any(),
        )
        for (v in values) {
            assertEquals("typeOf(${v::class.simpleName} $v)", charToType(baseTypeOf(v)), SettingsSchema.typeOf(v))
        }
    }

    @Test
    fun triggerTypeAndRangeAndValuesMatchTheBase() {
        for (name in baseTriggerTypes.keys + listOf("unknown")) {
            assertEquals("triggerType($name)", charToType(baseTriggerType("trig_7_$name")),
                SettingsSchema.triggerType("trig_7_$name"))
            assertEquals("triggerRange($name)", baseTriggerRange("trig_7_$name"), SettingsSchema.triggerRange("trig_7_$name"))
            assertEquals("triggerValues($name)", baseTriggerValues("trig_7_$name"), SettingsSchema.triggerValues("trig_7_$name"))
        }
        assertNull(SettingsSchema.triggerType("theme_mode"))
        assertNull(SettingsSchema.triggerValues("theme_mode"))
        assertEquals(SettingType.STRING, SettingsSchema.triggerType("trig_1_edge"))
        // The enum value sets were not narrowed.
        assertEquals(TriggerEdge.entries.map { it.wire }.toSet(), SettingsSchema.triggerValues("trig_1_edge"))
        assertEquals(TriggerGesture.entries.map { it.wire }.toSet(), SettingsSchema.triggerValues("trig_1_gesture"))
        assertEquals(TriggerOpen.entries.map { it.wire }.toSet(), SettingsSchema.triggerValues("trig_1_open"))
        assertEquals(CaptureMode.entries.map { it.pref }.toSet(), SettingsSchema.triggerValues("trig_1_mode"))
    }

    @Test
    fun validateAcceptsAndRejectsTheSameSettingsFileValues() {
        val values: Map<String, Any> = linkedMapOf(
            "theme_mode" to "dark",
            "theme_mode_unknown" to "dark",
            "history_on" to true,
            "idle_unload" to 30,
            "idle_unload_low" to 1,
            "idle_unload_high" to 1000,
            "ocr_scripts" to listOf("latin", "cyrillic"),
            "triggers" to "1,2",
            "trig_1_edge" to "left",
            "trig_1_edge_bad" to "left",
            "trig_2_edge" to "diagonal",
            "trig_3_length" to 100,
            "trig_4_gesture" to "swipe",
            "trig_4_open" to "release",
            "trig_4_mode" to "translate",
            "trig_5_hold" to 150,
            "secret_deepl_key" to "x",
            "stat_sent" to 1L,
            "blocklist_hosts_x" to 2,
            "theme_mode_wrong_type" to 3,
            "unknown_key" to "x",
        )
        // Base treats the same keys the same when the head schema knows them under the same types.
        val baseTypesAll = HashMap(baseTypes).apply {
            put("trig_1_edge", 's'); put("trig_2_edge", 's'); put("trig_3_length", 'i')
            put("trig_4_gesture", 's'); put("trig_4_open", 's'); put("trig_4_mode", 's'); put("trig_5_hold", 'i')
            put("theme_mode_wrong_type", 's'); put("theme_mode_unknown", 's'); put("idle_unload_low", 'i')
            put("idle_unload_high", 'i'); put("trig_1_edge_bad", 's')
            put("secret_deepl_key", 's'); put("stat_sent", 'i'); put("blocklist_hosts_x", 'i')
            put("triggers", 's')
        }
        val headTypesAll = HashMap(headTypes).apply {
            put("trig_1_edge", SettingType.STRING); put("trig_2_edge", SettingType.STRING); put("trig_3_length", SettingType.INT)
            put("trig_4_gesture", SettingType.STRING); put("trig_4_open", SettingType.STRING); put("trig_4_mode", SettingType.STRING)
            put("trig_5_hold", SettingType.INT); put("theme_mode_wrong_type", SettingType.STRING); put("theme_mode_unknown", SettingType.STRING)
            put("idle_unload_low", SettingType.INT); put("idle_unload_high", SettingType.INT); put("trig_1_edge_bad", SettingType.STRING)
            put("secret_deepl_key", SettingType.STRING)
            put("stat_sent", SettingType.INT); put("blocklist_hosts_x", SettingType.INT); put("triggers", SettingType.STRING)
        }
        val base = baseValidate(values, baseTypesAll, allowed, ranges)
        val head = headValidate(values, headTypesAll, allowed, ranges)
        assertEquals("kept keys", base.keys, head.keys)
        for (k in base.keys) assertEquals("value of $k", base[k], head[k])
        // Spot checks: the trigger choice values still come from the typed enums.
        assertTrue("left kept", "trig_1_edge" in head)
        assertTrue("diagonal dropped", "trig_2_edge" !in head)
        assertTrue("100 kept", "trig_3_length" in head)
        // The trigger slider range still rejects 101 and accepts 150 for hold, as the base did.
        assertTrue(headValidate(mapOf("trig_3_length" to 101), headTypesAll, allowed, ranges).isEmpty())
        assertTrue(baseValidate(mapOf("trig_3_length" to 101), baseTypesAll, allowed, ranges).isEmpty())
        assertEquals(1, headValidate(mapOf("trig_5_hold" to 150), headTypesAll, allowed, ranges).size)
        assertTrue(headValidate(mapOf("trig_5_hold" to 149), headTypesAll, allowed, ranges).isEmpty())
        assertTrue("mode translate kept", "trig_4_mode" in head)
        assertTrue("secret dropped", "secret_deepl_key" !in head)
        assertTrue("counter dropped", "blocklist_hosts_x" !in head)
        assertTrue("wrong type dropped", "theme_mode_wrong_type" !in head)
    }
}
