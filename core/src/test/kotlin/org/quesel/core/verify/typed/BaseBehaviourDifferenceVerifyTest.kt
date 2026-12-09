package org.quesel.core.verify.typed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen
import org.quesel.core.ml.PackKind
import org.quesel.core.net.Policy
import org.quesel.core.net.Translator
import org.quesel.core.settings.AfterSelection
import org.quesel.core.settings.CaptureFilter
import org.quesel.core.settings.ThemeColor

/**
 * Behavioural differences between the base (42b0255) and the head code for stored values the
 * settings screens and the import schema do not offer (an older build, a manually edited file,
 * a future build's value). Each test copies the base rule next to the head rule and asserts the
 * exact inputs whose result changed. They pass: they pin a difference the report calls out.
 */
class BaseBehaviourDifferenceVerifyTest {

    // ---------------------------------------------------------------- network policy (review 26)

    /** Base Prefs.s: a missing, blank or wrong-typed value reads the default. */
    private fun baseS(stored: String?, default: String) = stored?.takeIf { it.isNotBlank() } ?: default
    private fun basePolicy(feature: String, stored: String?) = baseS(stored, if (feature == "models") "wifi" else "any")
    private fun baseAllowed(feature: String, stored: String?, unmetered: Boolean): Boolean =
        when (basePolicy(feature, stored)) {
            "off" -> false
            "wifi" -> unmetered
            else -> true // the base let every unknown value through
        }

    private fun headPolicy(feature: String, stored: String?) =
        Policy.of(baseS(stored, if (feature == "models") "wifi" else "any")) ?: Policy.OFF
    private fun headAllowed(feature: String, stored: String?, unmetered: Boolean): Boolean =
        when (headPolicy(feature, stored)) {
            Policy.OFF -> false
            Policy.WIFI -> unmetered
            Policy.ANY -> true
        }

    @Test
    fun missingBlankAndKnownPoliciesStillMatchTheBase() {
        for (feature in listOf("search", "image", "translate", "ai", "models", "ocr", "unknown-feature")) {
            for (stored in listOf(null, "", "off", "wifi", "any")) {
                for (unmetered in listOf(true, false)) {
                    assertEquals("feature $feature stored '$stored' unmetered $unmetered",
                        baseAllowed(feature, stored, unmetered), headAllowed(feature, stored, unmetered))
                }
            }
        }
    }

    @Test
    fun unknownPoliciesBlockDeliberatelyWhereTheBaseAllowed() {
        // Decision after the review: an unknown policy stays OFF (privacy first). The base let
        // any value that is not exactly off/wifi through, so this one difference is kept on
        // purpose. Only a hand-edited preference, an older/newer build or an import written for
        // a future schema reaches it (SettingsFile rejects other values today); a missing or
        // blank key still reads the base default, and Net's error text then says "disabled".
        for (stored in listOf("on", "always", "Any", "OFF", "Wifi", " any", "allow-lan")) {
            for (unmetered in listOf(true, false)) {
                assertTrue("base allowed '$stored' (unmetered=$unmetered)", baseAllowed("search", stored, unmetered))
                assertFalse("head blocks '$stored' (unmetered=$unmetered)", headAllowed("search", stored, unmetered))
            }
        }
        assertEquals(Policy.OFF, headPolicy("search", "on"))
        // The missing key still uses the base defaults: any but for model downloads.
        assertEquals(Policy.ANY, headPolicy("search", null))
        assertEquals(Policy.WIFI, headPolicy("models", null))
    }

    // ---------------------------------------------------------------- appearance

    /** Base Theming.ACCENTS names, copied; the base else branch used this map. */
    private val baseAccents = setOf("blue", "teal", "green", "amber", "red", "pink")

    private fun baseAccentSeed(setting: String): Int? = when {
        setting == "custom" -> 0 // a parsed colour, not null
        setting in baseAccents -> 0
        else -> null
    }

    private fun headAccentSeed(setting: String): Int? {
        val c = ThemeColor.of(setting) ?: ThemeColor.WALLPAPER
        return if (c == ThemeColor.CUSTOM || c.wire in baseAccents) 0 else null
    }

    @Test
    fun unknownThemeColorNowUsesWallpaperColoursInsteadOfThePurpleDefault() {
        // Base: unknown -> accentSeed(null) -> no dynamic colours -> the Quesel purple theme.
        // Head: unknown -> ThemeColor.WALLPAPER -> DynamicColors.applyToActivityIfAvailable.
        assertNull(baseAccentSeed("purple"))
        assertNull(baseAccentSeed("RED"))
        assertNull(headAccentSeed("purple")) // no accent colour at all, so the purple default theme
        assertEquals(ThemeColor.WALLPAPER, ThemeColor.of("purple") ?: ThemeColor.WALLPAPER)
        // A known value is unchanged.
        assertEquals(0, headAccentSeed("red"))
    }

    /** Base Theming.FilterOverlay: glow only for "glow"; any other unknown value was no glow. */
    private fun baseDrawsGlow(kind: String) = kind == "glow"
    private fun headDrawsGlow(kind: String) = (CaptureFilter.of(kind) ?: CaptureFilter.GLOW) == CaptureFilter.GLOW

    @Test
    fun unknownCaptureFilterNowDrawsTheGlow() {
        assertFalse(baseDrawsGlow("bogus"))
        assertTrue(headDrawsGlow("bogus"))
        for (known in CaptureFilter.entries.map { it.wire }) assertEquals(known, baseDrawsGlow(known), headDrawsGlow(known))
    }

    /** Base LensActivity.onSelection: text is read only for the two stored actions. */
    private fun baseWantsText(action: String) = action == "text" || action == "translate"

    @Test
    fun unknownAfterSelectNowReadsTheSelection() {
        // Head Prefs.afterSelection: unknown -> TEXT (AfterSelection enum contract).
        val headAction = (AfterSelection.of("bogus") ?: AfterSelection.TEXT).wire
        assertFalse("the base did not read text for an unknown action", baseWantsText("bogus"))
        assertTrue("the head reads the selection", baseWantsText(headAction))
        // And reading can upload: LensActivity picks CloudOcr when online, ready and allowed.
        assertEquals("text", headAction)
    }

    // ---------------------------------------------------------------- triggers

    @Test
    fun unknownTriggerGestureAndOpenNowBehaveLikeAHold() {
        // Base EdgeService compares the stored trigger strings directly: an unknown gesture matches
        // no branch (no capture), an unknown "open" is not "hold" (opens on release).
        val gesture = "bogus"
        assertFalse("base: no gesture branch fires", gesture == "hold" || gesture == "double" || gesture == "swipe")
        assertEquals("head: unknown gesture is HOLD", TriggerGesture.HOLD, TriggerGesture.of(gesture) ?: TriggerGesture.HOLD)
        val open = "bogus"
        assertFalse("base openOnHold", open == "hold")
        assertTrue("head openOnHold", (TriggerOpen.of(open) ?: TriggerOpen.HOLD) == TriggerOpen.HOLD)
    }

    @Test
    fun unknownTriggerModeNowFollowsTheOverlayStartModeInsteadOfSelecting() {
        // Base Trigger.mode returned the raw string; EdgeService passed it on unless it was
        // "default"; LensActivity checked only "text"/"translate", so an unknown value selected.
        // Head Trigger.captureMode parses unknown as DEFAULT, EdgeService drops it and the
        // overlay starts in Prefs.onActivate.
        fun lensChecked(modeExtra: String?, startMode: String) = when (modeExtra ?: startMode) {
            "text" -> "text"
            "translate" -> "translate"
            else -> "select"
        }
        val baseExtra = "longshot" // base Trigger.mode.takeIf { it != "default" }
        val headMode = CaptureMode.of("longshot") ?: CaptureMode.DEFAULT
        val headExtra = if (headMode == CaptureMode.DEFAULT) null else headMode.pref
        assertEquals("select", lensChecked(baseExtra, startMode = "text"))
        assertEquals("text", lensChecked(headExtra, startMode = "text"))
    }

    // ---------------------------------------------------------------- translation (review 26)

    /** Base Translation.translate chain; copied. */
    private fun baseChain(engine: String, fallback: String) =
        listOf(engine, fallback).filter { it != "none" }.distinct()

    /** Head Translation.translate chain; copied (Prefs.translatorKind/default, Prefs.translatorFallbackKind). */
    private fun headChain(engine: String, fallback: String) =
        listOfNotNull(Translator.of(engine) ?: Translator.LOCAL, Translator.of(fallback)).distinct()

    @Test
    fun regularTranslationChainsMatchTheBase() {
        for (engine in Translator.entries.map { it.id }) {
            for (fallback in listOf("none") + Translator.entries.map { it.id }) {
                assertEquals("engine $engine fallback $fallback",
                    baseChain(engine, fallback), headChain(engine, fallback).map { it.id })
            }
        }
    }

    @Test
    fun unknownOrNoneEngineNowRunsOnDeviceInsteadOfTheFallback() {
        // "none" was filtered by the base and is not offered for translate_engine (only fallback),
        // so these inputs come from a hand-edited preference or an older file.
        assertEquals(listOf("deepl"), baseChain("none", "deepl"))
        assertEquals(listOf("local", "deepl"), headChain("none", "deepl").map { it.id })
        assertTrue("base chain is empty, so translation fails", baseChain("none", "none").isEmpty())
        assertEquals(listOf("local"), headChain("none", "none").map { it.id }) // head runs on device
        assertEquals(listOf("local", "deepl"), headChain("bogus", "deepl").map { it.id }) // head: local first
        assertEquals(listOf("bogus", "deepl"), baseChain("bogus", "deepl"))         // base tried the typo first
        assertTrue(baseChain("bogus", "deepl").first() != headChain("bogus", "deepl").first().id)
    }

    // ---------------------------------------------------------------- model kinds (review 8)

    @Test
    fun aFutureOcrKindIsNoLongerCountedInTheModelSummary() {
        // Base ModelSummaries: kind.startsWith("ocr"). Head: PackKind.of(kind reloaded)?.ocr.
        val future = "ocr-det-v7"
        assertTrue("base counted it", future.startsWith("ocr"))
        assertFalse("head ignores an unknown kind", PackKind.of(future)?.ocr == true)
        assertNull(PackKind.of(future))
    }
}
