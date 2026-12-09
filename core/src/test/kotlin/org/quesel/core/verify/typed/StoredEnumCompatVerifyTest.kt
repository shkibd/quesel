package org.quesel.core.verify.typed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TileAction
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen
import org.quesel.core.ml.PackKind
import org.quesel.core.net.Feature
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.Policy
import org.quesel.core.net.TextEngine
import org.quesel.core.net.Translator
import org.quesel.core.ocr.Script
import org.quesel.core.settings.Accel
import org.quesel.core.settings.AfterSelection
import org.quesel.core.settings.BubbleStyle
import org.quesel.core.settings.CaptureFilter
import org.quesel.core.settings.CapturePalette
import org.quesel.core.settings.OcrSpeed
import org.quesel.core.settings.ScreenAction
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor
import org.quesel.core.settings.ThemeMode

/**
 * Independent verification of the typed-state conversion: the strings the base (42b0255) wrote
 * to and read from SharedPreferences/JSON must still parse to the same choice. The base value
 * lists below are copied from the base source and from res/values/arrays.xml at 42b0255.
 */
class StoredEnumCompatVerifyTest {

    private fun <T> assertRoundTrips(values: List<String>, all: List<T>, of: (String?) -> T?) {
        assertEquals("the enum lost or added a stored value", values.size, all.size)
        for (v in values) assertNotNull("stored value '$v' no longer parses", of(v))
        for (v in listOf(null, "", "Unknown", "unknown", " other")) {
            assertNull("a value outside the stored set must not parse: '$v'", of(v))
        }
    }

    // ---------------------------------------------------------------- capture (review 23)

    @Test
    fun captureModesKeepTheBaseStoredStrings() {
        assertRoundTrips(listOf("default", "select", "text", "translate"),
            CaptureMode.entries, { v -> CaptureMode.of(v) })
        assertEquals("Select is the base default of on_activate",
            CaptureMode.SELECT, CaptureMode.of("select") ?: CaptureMode.SELECT)
        assertRoundTrips(listOf("select", "text", "translate"), TileAction.entries, { v -> TileAction.of(v) })
        for (a in TileAction.entries) {
            assertEquals("tile action ${a.id} must open the same capture mode", a.id, a.mode.pref)
        }
    }

    @Test
    fun tileActionDefaultsPerSlotMatchTheBase() {
        // Base Prefs.tileAction: when (slot) { 2 -> "text"; 3 -> "translate"; else -> "select" }.
        fun base(slot: Int) = when (slot) { 2 -> "text"; 3 -> "translate"; else -> "select" }
        // Head Prefs.tileAction, copied because Prefs needs Android.
        fun head(slot: Int): TileAction? = TileAction.of(
            if (slot == 2) TileAction.TEXT.id else if (slot == 3) TileAction.TRANSLATE.id else TileAction.SELECT.id
        )
        for (slot in listOf(-1, 0, 1, 2, 3, 4)) assertEquals("slot $slot default", base(slot), head(slot)?.id)
    }

    // ---------------------------------------------------------------- triggers (review 34)

    @Test
    fun triggerSettingsKeepTheBaseStoredStrings() {
        assertRoundTrips(listOf("bottom", "top", "left", "right"), TriggerEdge.entries, { v -> TriggerEdge.of(v) })
        assertRoundTrips(listOf("hold", "double", "swipe"), TriggerGesture.entries, { v -> TriggerGesture.of(v) })
        assertRoundTrips(listOf("hold", "release"), TriggerOpen.entries, { v -> TriggerOpen.of(v) })
        assertTrue(TriggerEdge.LEFT.vertical)
        assertTrue(TriggerEdge.RIGHT.vertical)
        assertFalse(TriggerEdge.BOTTOM.vertical)
        assertEquals(false, TriggerEdge.TOP.vertical)
    }

    // ---------------------------------------------------------------- appearance (review 34)

    @Test
    fun appearanceSettingsKeepTheBaseStoredStrings() {
        assertRoundTrips(listOf("system", "light", "dark"), ThemeMode.entries, { v -> ThemeMode.of(v) })
        assertRoundTrips(listOf("wallpaper", "default", "blue", "teal", "green", "amber", "red", "pink", "custom"),
            ThemeColor.entries, { v -> ThemeColor.of(v) })
        assertRoundTrips(listOf("default", "custom"), ThemeBackground.entries, { v -> ThemeBackground.of(v) })
        assertRoundTrips(listOf("none", "glow", "dim", "grey", "sepia", "warm", "cool", "contrast", "invert", "tint"),
            CaptureFilter.entries, { v -> CaptureFilter.of(v) })
        assertRoundTrips(listOf("prism", "aurora", "sunset", "ocean", "forest", "candy", "custom"),
            CapturePalette.entries, { v -> CapturePalette.of(v) })
        assertRoundTrips(listOf("overlay", "system"), BubbleStyle.entries, { v -> BubbleStyle.of(v) })
        assertRoundTrips(listOf("image", "transcribe", "translate", "chat"), ScreenAction.entries, { v -> ScreenAction.of(v) })
        assertRoundTrips(listOf("text", "translate", "image", "none"), AfterSelection.entries, { v -> AfterSelection.of(v) })
    }

    // ---------------------------------------------------------------- engines (review 26, 34)

    @Test
    fun engineSettingsKeepTheBaseStoredStrings() {
        assertRoundTrips(listOf("cpu", "xnnpack", "nnapi"), Accel.entries, { v -> Accel.of(v) })
        assertRoundTrips(listOf("fast", "balanced", "accurate"), OcrSpeed.entries, { v -> OcrSpeed.of(v) })
        assertEquals(listOf("cpu", "xnnpack", "nnapi"), Accel.entries.map { it.wire })
        assertEquals(listOf("fast", "balanced", "accurate"), OcrSpeed.entries.map { it.wire })
    }

    @Test
    fun networkAndProviderIdsKeepTheBaseStrings() {
        // Base Net constants: SEARCH IMAGE TRANSLATE AI MODELS OCR.
        assertEquals(listOf("search", "image", "translate", "ai", "models", "ocr"), Feature.entries.map { it.key })
        assertEquals(listOf("off", "wifi", "any"), Policy.entries.map { it.wire })
        // Base Engines.TRANSLATORS / IMAGE_ENGINES / text_engine_values / image_engine_values.
        assertEquals(listOf("local", "deepl", "google", "microsoft", "libretranslate", "ai"),
            Translator.entries.map { it.id })
        assertEquals(listOf("google", "bing", "yandex", "tineye", "custom"), ImageProvider.entries.map { it.id })
        assertEquals(listOf("duckduckgo", "google", "bing", "startpage", "brave", "ecosia", "qwant", "searxng", "custom"),
            TextEngine.entries.map { it.id })
        for (e in TextEngine.entries) assertEquals(e, TextEngine.of(e.id))
        for (e in ImageProvider.entries) assertEquals(e, ImageProvider.of(e.id))
        for (e in Translator.entries) assertEquals(e, Translator.of(e.id))
    }

    @Test
    fun providerLabelsMatchTheBaseMaps() {
        val baseText = mapOf("duckduckgo" to "DuckDuckGo", "google" to "Google", "bing" to "Bing",
            "startpage" to "Startpage", "brave" to "Brave", "ecosia" to "Ecosia", "qwant" to "Qwant",
            "searxng" to "SearXNG", "custom" to "Custom")
        val baseImage = mapOf("google" to "Google Lens", "bing" to "Bing", "yandex" to "Yandex",
            "tineye" to "TinEye", "custom" to "Custom")
        val baseTranslator = mapOf("local" to "On device", "deepl" to "DeepL", "google" to "Google Cloud",
            "microsoft" to "Microsoft", "libretranslate" to "LibreTranslate", "ai" to "AI assistant")
        assertEquals(baseText, TextEngine.entries.associate { it.id to it.label })
        assertEquals(baseImage, ImageProvider.entries.associate { it.id to it.label })
        assertEquals(baseTranslator, Translator.entries.associate { it.id to it.label })
    }

    @Test
    fun imageQueryParameterMatchesTheBaseWhen() {
        // Base Engines.withQuery: "google", "bing" -> "q"; "yandex" -> "text"; else no words.
        fun base(engine: String): String? = when (engine) {
            "google", "bing" -> "q"
            "yandex" -> "text"
            else -> null
        }
        for (id in ImageProvider.entries.map { it.id } + listOf("unknown", "")) {
            assertEquals("query parameter for '$id'", base(id), ImageProvider.of(id)?.queryParam)
        }
    }

    // ---------------------------------------------------------------- model catalogue (review 8)

    @Test
    fun packKindsMatchTheCatalogueStrings() {
        // Every "kind" in app/src/main/assets/models.json at 42b0255.
        val catalogue = listOf("mt", "ocr-det", "ocr-det-v6", "ocr-rec", "ocr-rec-v6", "vision")
        assertEquals(catalogue.toSet(), PackKind.entries.map { it.id }.toSet())
        for (k in catalogue) {
            // Base predicates: kind == "mt", kind == "ocr-rec", kind == "vision", kind.startsWith("ocr").
            assertEquals("mt for $k", k == "mt", PackKind.of(k) == PackKind.MT)
            assertEquals("ocr-rec for $k", k == "ocr-rec", PackKind.of(k) == PackKind.OCR_REC)
            assertEquals("vision for $k", k == "vision", PackKind.of(k) == PackKind.VISION)
            assertEquals("ocr summary for $k", k.startsWith("ocr"), PackKind.of(k)?.ocr == true)
        }
    }

    @Test
    fun scriptsMatchTheBaseIdList() {
        // Base ScriptMerge.SCRIPTS, in the order the dominant-script tie break uses.
        assertEquals(listOf("latin", "cyrillic", "greek", "arabic", "devanagari", "thai", "korean", "cjk"),
            Script.entries.map { it.id })
        for (s in Script.entries) assertEquals(s, Script.of(s.id))
        assertNull(Script.of("klingon"))
        assertEquals(setOf(Script.LATIN, Script.CYRILLIC), Script.known(listOf("latin", "klingon", "cyrillic")))
        assertEquals(emptySet<Script>(), Script.known(null))
    }
}
