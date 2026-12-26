package org.quesel.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Independent check that the explicit safe import set matches the preferences the app really
 * has: every listed key exists, and every other current key stays sensitive. The old prefix rule
 * is kept here as a copy so the test also proves the switch to an explicit set changed nothing
 * for today's keys, and a new key cannot become auto-imported by name alone.
 *
 * The keys are declared in the app module, so the test only runs when the repository layout is
 * found (a missing checkout skips, never fails).
 */
class SafePrefixesTest {
    /** The rule the app used before the explicit set; a copy so a behaviour change is caught. */
    private val oldPrefixes = listOf(
        "theme_", "capture_", "anim", "haptic", "reading_anim", "option_style", "panel_",
        "results_height", "show_close", "show_modes", "edge_hide_landscape", "ocr_scripts", "ocr_speed",
        "bubble_", "show_settings", "action_order", "provider_icons", "provider_look", "outline_", "lasso_",
    )
    private val oldSafeTrigger = setOf(
        "enabled", "edge", "gesture", "length", "thickness", "offset", "hold", "visible",
        "passthrough", "haptic", "open",
    )

    private fun oldSensitive(key: String): Boolean {
        if (key == "triggers") return false
        if (key.startsWith("trig_")) return key.substringAfterLast('_') !in oldSafeTrigger
        return oldPrefixes.none { key.startsWith(it) }
    }

    private fun repoRoot(): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(6) {
            val f = d ?: return null
            if (File(f, "app/src/main/res/values/arrays.xml").isFile) return f
            d = f.parentFile
        }
        return null
    }

    /** Top-level preference keys: the XML pages, the typed accessors in Prefs.kt and `KEY` constants. */
    private fun currentKeys(root: File): Set<String> {
        val keys = HashSet<String>()
        File(root, "app/src/main/res/xml").listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty()
            .forEach { f -> Regex("""app:key="([^"]+)"""").findAll(f.readText()).forEach { keys += it.groupValues[1] } }
        val prefs = File(root, "app/src/main/kotlin/org/quesel/Prefs.kt").readText()
        Regex("""\b(?:b|i|s|put|contains|getString|getStringSet|getBoolean|getInt)\("([^"$]+)"""")
            .findAll(prefs).forEach { keys += it.groupValues[1] }
        for (name in listOf("Prefs.kt", "capture/Triggers.kt", "AiEndpoints.kt", "OwnSearches.kt", "ui/ProviderLooks.kt")) {
            val f = File(root, "app/src/main/kotlin/org/quesel/$name")
            if (f.isFile) Regex("""\bKEY = "([^"]+)"""").findAll(f.readText()).forEach { keys += it.groupValues[1] }
        }
        return keys
    }

    @Test
    fun explicitSafeKeysAreCurrentAndMatchTheOldRule() {
        val root = repoRoot()
        assumeTrue("app module sources not found next to the core module", root != null)
        root ?: return

        val keys = currentKeys(root)
        assertTrue("no preference keys found in the app sources", keys.size > 100)
        for (key in keys) {
            assertEquals("sensitivity of \"$key\" changed", oldSensitive(key), SettingsSensitivity.isSensitive(key))
        }
        for (key in SettingsSensitivity.SAFE_KEYS) {
            assertTrue("safe key \"$key\" is not a current preference key", key in keys)
        }

        // Per-trigger fields: the harmless ones stay safe, the start mode does not.
        assertFalse(SettingsSensitivity.isSensitive("trig_1_enabled"))
        assertFalse(SettingsSensitivity.isSensitive("trig_1_haptic"))
        assertTrue(SettingsSensitivity.isSensitive("trig_1_mode"))
        // The legacy after-selection switches are sensitive, so a "Skip these" import never
        // applies them (and must not drop the stored after_select).
        assertTrue(SettingsSensitivity.isSensitive("auto_image_search"))
        assertTrue(SettingsSensitivity.isSensitive("auto_ocr_selection"))
        assertTrue("a key the list does not have must stay sensitive", SettingsSensitivity.isSensitive("future_url"))
        assertTrue(SettingsSensitivity.isSensitive("text_custom_url"))
        assertTrue(SettingsSensitivity.isSensitive("own_searches"))
    }
}
