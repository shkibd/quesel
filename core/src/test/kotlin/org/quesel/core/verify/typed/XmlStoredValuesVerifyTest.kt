package org.quesel.core.verify.typed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TileAction
import org.quesel.core.capture.TriggerOpen
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.Policy
import org.quesel.core.net.TextEngine
import org.quesel.core.net.Translator
import org.quesel.core.settings.AfterSelection
import org.quesel.core.settings.BubbleStyle
import org.quesel.core.settings.CaptureFilter
import org.quesel.core.settings.CapturePalette
import org.quesel.core.settings.ScreenAction
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor
import org.quesel.core.settings.ThemeMode

/**
 * Independent verification that the string forms of the typed settings still match the values
 * the app writes from XML: every `entryValues` item of a converted ListPreference and every
 * `defaultValue` must parse, and the enum must not hold a value the XML does not offer.
 *
 * The XML lives in the app module, so the test only runs when the repository layout is found
 * (as with the core fixtures: a missing file skips, never fails).
 */
class XmlStoredValuesVerifyTest {

    private fun repoRoot(): File? {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(6) {
            val f = d ?: return null
            if (File(f, "app/src/main/res/values/arrays.xml").isFile) return f
            d = f.parentFile
        }
        return null
    }

    private fun arrayItems(text: String, name: String): List<String> {
        val m = Regex("""<string-array name="${Regex.escape(name)}">(.*?)</string-array>""",
            RegexOption.DOT_MATCHES_ALL).find(text) ?: return emptyList()
        return Regex("""<item>(.*?)</item>""").findAll(m.groupValues[1]).map { it.groupValues[1] }.toList()
    }

    private fun defaultValue(xml: String, key: String): String? {
        val tag = Regex("""<ListPreference[^>]*app:key="${Regex.escape(key)}"[^>]*>""").find(xml)?.value ?: return null
        return Regex("""app:defaultValue="([^"]*)"""").find(tag)?.groupValues?.get(1)
    }

    @Test
    fun everyConvertedEntryValueParsesToTheEnum() {
        val found = repoRoot()
        assumeTrue("app module XML not found next to the core module", found != null)
        val root = found ?: return
        val arrays = File(root, "app/src/main/res/values/arrays.xml").readText()

        fun enumValues(name: String): Set<String> {
            val values = arrayItems(arrays, name)
            assertTrue("array $name missing from arrays.xml", values.isNotEmpty())
            return values.toSet()
        }

        assertEquals(enumValues("policy_values"), Policy.entries.map { it.wire }.toSet())
        assertEquals(enumValues("theme_mode_values"), ThemeMode.entries.map { it.wire }.toSet())
        assertEquals(enumValues("theme_color_values"), ThemeColor.entries.map { it.wire }.toSet())
        assertEquals(enumValues("theme_bg_values"), ThemeBackground.entries.map { it.wire }.toSet())
        assertEquals(enumValues("capture_filter_values"), CaptureFilter.entries.map { it.wire }.toSet())
        assertEquals(enumValues("capture_palette_values"), CapturePalette.entries.map { it.wire }.toSet())
        assertEquals(enumValues("bubble_style_values"), BubbleStyle.entries.map { it.wire }.toSet())
        assertEquals(enumValues("activate_values"), TileAction.entries.map { it.id }.toSet())
        assertEquals(enumValues("after_select_values"), AfterSelection.entries.map { it.wire }.toSet())
        assertEquals(enumValues("screen_button_values"), ScreenAction.entries.map { it.id }.toSet())
        assertEquals(enumValues("edge_open_values"), TriggerOpen.entries.map { it.wire }.toSet())
        assertEquals(enumValues("text_engine_values"), TextEngine.entries.map { it.id }.toSet())
        assertEquals(enumValues("image_engine_values"), ImageProvider.entries.map { it.id }.toSet())
        assertEquals(enumValues("tr_engine_values"), Translator.entries.map { it.id }.toSet())

        val fallbacks = enumValues("tr_fallback_values")
        assertEquals("none plus every translator", Translator.entries.size + 1, fallbacks.size)
        assertNull("none is not a translator", Translator.of("none"))
        for (v in fallbacks - "none") assertNotNull("fallback '$v' must be a known translator", Translator.of(v))
    }

    @Test
    fun everyConvertedDefaultValueParsesAndMatchesTheHeadDefault() {
        val found = repoRoot()
        assumeTrue("app module XML not found next to the core module", found != null)
        val root = found ?: return
        val dir = File(root, "app/src/main/res/xml")
        val xml = dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") }.orEmpty()
            .joinToString("\n") { it.readText() }

        fun default(key: String) = defaultValue(xml, key)

        assertEquals(ThemeMode.SYSTEM.wire, default("theme_mode"))
        assertEquals(ThemeColor.WALLPAPER.wire, default("theme_color"))
        assertEquals(ThemeBackground.DEFAULT.wire, default("theme_background"))
        assertEquals(CaptureFilter.GLOW.wire, default("capture_filter"))
        assertEquals(CapturePalette.PRISM.wire, default("capture_palette"))
        assertEquals(BubbleStyle.OVERLAY.wire, default("bubble_style"))
        assertEquals(CaptureMode.SELECT.pref, default("on_activate"))
        assertEquals(AfterSelection.IMAGE.wire, default("after_select"))
        assertEquals(ScreenAction.IMAGE.id, default("screen_button"))
        assertEquals(TileAction.SELECT.id, default("tile_1_action"))
        assertEquals(TileAction.TEXT.id, default("tile_2_action"))
        assertEquals(TileAction.TRANSLATE.id, default("tile_3_action"))
        assertEquals(TextEngine.DUCKDUCKGO.id, default("text_engine"))
        assertEquals(ImageProvider.GOOGLE.id, default("image_engine"))
        assertEquals(Translator.LOCAL.id, default("translate_engine"))
        assertEquals("none", default("translate_fallback"))

        for ((key, value) in mapOf(
            "theme_mode" to ThemeMode.of(default("theme_mode")),
            "theme_color" to ThemeColor.of(default("theme_color")),
            "theme_background" to ThemeBackground.of(default("theme_background")),
            "capture_filter" to CaptureFilter.of(default("capture_filter")),
            "capture_palette" to CapturePalette.of(default("capture_palette")),
            "bubble_style" to BubbleStyle.of(default("bubble_style")),
            "on_activate" to CaptureMode.of(default("on_activate")),
            "after_select" to AfterSelection.of(default("after_select")),
            "screen_button" to ScreenAction.of(default("screen_button")),
        )) assertNotNull("default of $key must parse", value)
    }
}
