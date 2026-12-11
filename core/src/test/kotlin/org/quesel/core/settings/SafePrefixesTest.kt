package org.quesel.core.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Independent check that every harmless prefix in the app's `SettingsFile.SAFE_PREFIXES` still
 * begins a real preference key: a renamed key otherwise turns a benign setting into a sensitive
 * one and makes an import ask for consent it does not need. The keys are declared in the app
 * module, so the test only runs when the repository layout is found (a missing checkout skips,
 * never fails), as [org.quesel.core.verify.typed.XmlStoredValuesVerifyTest] does.
 */
class SafePrefixesTest {

    private fun repoRoot(): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(6) {
            val f = d ?: return null
            if (File(f, "app/src/main/res/values/arrays.xml").isFile) return f
            d = f.parentFile
        }
        return null
    }

    /** Literals passed to the preference accessors in Prefs.kt, plus the `KEY` constants. */
    private fun prefKeys(source: String): Set<String> {
        val keys = HashSet<String>()
        Regex("""\b(?:b|i|s|put|contains|getString|getStringSet|getBoolean|getInt)\("([^"]+)"""").findAll(source)
            .forEach { keys += it.groupValues[1] }
        Regex("""\bKEY = "([^"]+)"""").findAll(source).forEach { keys += it.groupValues[1] }
        return keys
    }

    @Test
    fun everySafePrefixMatchesARealPreferenceKey() {
        val root = repoRoot()
        assumeTrue("app module sources not found next to the core module", root != null)
        root ?: return

        val settings = File(root, "app/src/main/kotlin/org/quesel/SettingsFile.kt").readText()
        val block = Regex("""private val SAFE_PREFIXES = listOf\((.*?)\)""", RegexOption.DOT_MATCHES_ALL)
            .find(settings)?.groupValues?.get(1) ?: error("SAFE_PREFIXES not found in SettingsFile.kt")
        val prefixes = Regex(""""([^"]+)"""").findAll(block).map { it.groupValues[1] }.toList()
        assertTrue("SAFE_PREFIXES parsed as empty", prefixes.isNotEmpty())

        val keys = HashSet<String>()
        File(root, "app/src/main/res/xml").listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty()
            .forEach { f -> Regex("""app:key="([^"]+)"""").findAll(f.readText()).forEach { keys += it.groupValues[1] } }
        for (name in listOf("Prefs.kt", "capture/Triggers.kt", "AiEndpoints.kt")) {
            val f = File(root, "app/src/main/kotlin/org/quesel/$name")
            if (f.isFile) keys += prefKeys(f.readText())
        }
        assertTrue("no preference keys found in the app sources", keys.isNotEmpty())

        for (prefix in prefixes) {
            assertTrue("no preference key starts with \"$prefix\" (known keys: ${keys.size})",
                keys.any { it.startsWith(prefix) })
        }

        // The two stale names and the opt-in page script are what this check is about.
        assertFalse(prefixes.any { it == "close_button" })
        assertFalse(prefixes.any { it == "hide_landscape" })
        assertFalse("page_theme is opt-in and must stay sensitive", "page_theme" in prefixes)
        assertTrue("show_close", "show_close" in prefixes)
        assertTrue("edge_hide_landscape", "edge_hide_landscape" in prefixes)
    }
}
