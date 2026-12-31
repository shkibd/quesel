package org.quesel

import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TileAction
import org.quesel.core.net.Feature
import org.quesel.core.net.Policy
import org.quesel.core.settings.Accel
import org.quesel.core.settings.AfterSelection
import org.quesel.core.settings.AudioSourceKind
import org.quesel.core.settings.BubbleStyle
import org.quesel.core.settings.CaptureFilter
import org.quesel.core.settings.CapturePalette
import org.quesel.core.settings.OcrSpeed
import org.quesel.core.settings.PullAction
import org.quesel.core.settings.ScreenAction
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor
import org.quesel.core.settings.ThemeMode
import org.quesel.core.ocr.Script
import java.util.Locale

/** Typed view over the default SharedPreferences. Defaults here must match res/xml/prefs_*.xml. */
object Prefs {
    val sp: SharedPreferences by lazy { PreferenceManager.getDefaultSharedPreferences(App.instance) }
    // A preference written with another type falls back to the default instead of crashing the screen.
    private fun b(k: String, d: Boolean) = runSafely { sp.getBoolean(k, d) }.getOrDefault(d)
    private fun i(k: String, d: Int) = runSafely { sp.getInt(k, d) }.getOrElse { sp.getString(k, null)?.toIntOrNull() ?: d }
    private fun s(k: String, d: String) = runSafely { sp.getString(k, d) }.getOrNull()?.takeIf { it.isNotBlank() } ?: d
    // Activation. The old single-strip edge_* keys are read only by Triggers.migrate().
    val edgeHideLandscape get() = b("edge_hide_landscape", true)
    // Read on every window change and edge touch: parsed again only when the setting changed.
    @Volatile private var excluded: Pair<String, Set<String>> = "" to emptySet()
    val excludedApps: Set<String> get() {
        val raw = s("edge_excluded", "")
        excluded.let { if (it.first == raw) return it.second }
        return raw.split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet().also { excluded = raw to it }
    }
    /** The overlay's start mode; an unknown stored value opens in Select. */
    val activateMode get() = CaptureMode.of(s("on_activate", "select")) ?: CaptureMode.SELECT

    // Floating bubble and Quick Settings tiles
    val bubbleOn get() = b("bubble_on", false)
    val bubbleStyleId get() = s("bubble_style", BubbleStyle.OVERLAY.wire) // written back unchanged by the settings row
    val bubbleStyle get() = BubbleStyle.of(bubbleStyleId) ?: BubbleStyle.OVERLAY
    val bubbleSizeDp get() = i("bubble_size", 56)
    val bubbleOpacity get() = i("bubble_opacity", 90)
    /** The bubble rests on the left edge (stored as "left"/"right"; anything else is the right). */
    val bubbleOnLeft get() = s("bubble_side", "right") == "left"
    /** Height as % of the screen, from the top. */
    val bubblePos get() = i("bubble_pos", 55)
    fun tileActionId(slot: Int) = s("tile_${slot}_action", if (slot == 2) TileAction.TEXT.id else if (slot == 3) TileAction.TRANSLATE.id else TileAction.SELECT.id)
    /** A tile's action; null when an imported file or a newer build names one this build lacks. */
    fun tileAction(slot: Int): TileAction? = TileAction.of(tileActionId(slot))

    // Overlay
    val showModes get() = b("show_modes", false) // Text / Translate toggle at the top
    val showSource get() = b("show_source", false) // On device / Online toggle under it
    var online: Boolean
        get() = b("source_online", false)
        set(v) = put("source_online", v)
    val compactOptions get() = s("option_style", "chips") == "text"
    /** sheet: the bottom panel; bar: a floating search bar that grows into the panel when needed. */
    val floatingBar get() = s("panel_style", "bar") == "bar"
    /** What a tap on the bar's bottom arrow does; an unknown stored value hides the controls. */
    val pullAction get() = PullAction.of(s("pull_action", "hide")) ?: PullAction.HIDE_CONTROLS
    val panelAtStart get() = b("panel_at_start", true) // the panel (or bar) is shown before anything is selected
    val showClose get() = b("show_close", true)
    /** A gear in the overlay's top corner that opens Quesel's settings. */
    val showSettings get() = b("show_settings", false)
    /** Short ticks for the overlay's interactions (the screen-edge triggers have their own switch). */
    val haptics get() = b("haptics", true)
    val resultsFull get() = s("results_height", "half") == "full" // web results open at full height
    val animations get() = b("animations", true)
    /** While text is being read in Text mode: off | scan (a band sweeping down) | glow (a light around the edge). */
    val readingAnim get() = s("reading_anim", "glow")
    /** Long screenshot direction: ask (a menu before it starts) | down | up | both (the whole page, from the top). */
    val longDirection get() = s("capture_long_direction", "ask")
    /** Long screenshot: wait longer after each scroll, for pages that load content as they scroll. */
    val longSlow get() = s("capture_long_pace", "normal") == "slow"

    // Appearance
    val themeMode get() = ThemeMode.of(s("theme_mode", ThemeMode.SYSTEM.wire)) ?: ThemeMode.SYSTEM
    val themeColor get() = ThemeColor.of(s("theme_color", ThemeColor.WALLPAPER.wire)) ?: ThemeColor.DEFAULT
    val themeCustom get() = s("theme_custom", "#3F51B5")
    val themeBackground get() = ThemeBackground.of(s("theme_background", ThemeBackground.DEFAULT.wire)) ?: ThemeBackground.DEFAULT
    /** Pure black backgrounds in the dark theme (AMOLED); ignored with a custom background. */
    val themeBlack get() = b("theme_black", false)
    val themeBgCustom get() = s("theme_bg_custom", "#101418")
    /** Experimental: result pages in the panel get the panel's background colour ([org.quesel.ui.PageTheme]). */
    val pageTheme get() = b("page_theme", false)
    val captureFilter get() = CaptureFilter.of(s("capture_filter", CaptureFilter.GLOW.wire)) ?: CaptureFilter.NONE
    val capturePalette get() = CapturePalette.of(s("capture_palette", CapturePalette.PRISM.wire)) ?: CapturePalette.PRISM
    val captureStrength get() = i("capture_strength", 35)
    val captureBrightness get() = i("capture_brightness", 100)
    val captureC1 get() = s("capture_c1", "#5B8DEF")
    val captureC2 get() = s("capture_c2", "#E2557B")
    val captureC3 get() = s("capture_c3", "#F4B740")
    val captureGrain get() = i("capture_grain", 35)
    // Local analysis
    val autoQr get() = b("auto_qr", true)
    val preRead get() = b("pre_read", true) // read the whole screen on device as the overlay opens; selections then answer from it
    val textReady get() = preRead && b("text_ready", true) // the words read in advance can be tapped without opening Text
    /** Whether selected text may go to the platform TextClassifier for dates and addresses (another app: ASI or the maker's); language identification does not use it. */
    val textClassifier get() = b("text_classifier", true)
    val appText get() = b("app_text", true) // take the text apps expose to accessibility services (exact and instant)
    val smartSelect get() = b("smart_select", true) // select the object under the finger instead of a fixed square; falls back to the square
    val circleObjects get() = b("circle_objects", true) // a circle around one object selects exactly that object
    val markObjects get() = b("mark_objects", true) // glow objects at open; a tap inside one selects it
    val objectAlone get() = b("object_alone", false) // image search leaves out what is around a tapped object
    /** Text recognition speed; an unknown stored value uses Balanced (PP-OCRv5 mobile). */
    val ocrSpeed get() = OcrSpeed.of(s("ocr_speed", OcrSpeed.BALANCED.wire)) ?: OcrSpeed.BALANCED
    val ocrEngine get() = org.quesel.core.settings.OcrEngine.of(s("ocr_engine", org.quesel.core.settings.OcrEngine.QUESEL_OCR.wire)) ?: org.quesel.core.settings.OcrEngine.QUESEL_OCR // see migrate() for older installs
    /** What happens after a selection; an unknown stored value does nothing (it never reads or uploads). */
    val afterSelection get() = AfterSelection.of(s("after_select", AfterSelection.TEXT.wire)) ?: AfterSelection.NONE
    /** What the search bar's screen button does; an unknown stored value searches the image. */
    val screenAction get() = ScreenAction.of(s("screen_button", ScreenAction.IMAGE.id)) ?: ScreenAction.IMAGE
    val audioSource get() = AudioSourceKind.of(s("audio_source", AudioSourceKind.PLAYBACK.wire)) ?: AudioSourceKind.PLAYBACK

    /** Carries settings of older versions over (also after importing an old export). */
    fun migrate(fresh: Boolean = sp.all.isEmpty()) {
        // Quesel OCR is the engine new installs start with. An older install that never chose keeps
        // Classic, whose models it has. Written down at once, so that the two stay apart later.
        if (!sp.contains("ocr_engine")) { if (!fresh) org.quesel.capture.Triggers.keepVisible(); put("ocr_engine", (if (fresh) org.quesel.core.settings.OcrEngine.QUESEL_OCR else org.quesel.core.settings.OcrEngine.CLASSIC).wire) }
        // Older imports could copy secret_* keys into the default preferences as plaintext.
        val plaintextSecrets = sp.all.keys.filter { it.startsWith("secret_") }
        if (plaintextSecrets.isNotEmpty()) sp.edit().also { e -> plaintextSecrets.forEach(e::remove) }.apply()
        AiEndpoints.migrate()
        OwnSearches.migrate()
        if (!sp.contains("after_select") && (sp.contains("auto_image_search") || sp.contains("auto_ocr_selection"))) {
            put("after_select", when { b("auto_image_search", false) -> "image"; !b("auto_ocr_selection", true) -> "none"; else -> "text" })
        }
        // "Pure black" was briefly a background choice; it is its own switch again.
        if (s("theme_background", "default") == "black") { put("theme_black", true); put("theme_background", "default") }
        if (sp.contains("auto_image_search") || sp.contains("auto_ocr_selection")) sp.edit().remove("auto_image_search").remove("auto_ocr_selection").apply()
        // The old "Use a full host list" switch is now the StevenBlack preset list; its cache file goes too.
        if (sp.contains("web_block_full")) {
            val urls = org.quesel.core.net.BlocklistPresets.migrated(blocklistUrls, sp.getBoolean("web_block_full", false))
            sp.edit().putString("web_block_urls", urls.joinToString("\n")).remove("web_block_full").apply()
            // Best effort: a leftover cache file is harmless, the new URL list is what matters.
            runSafely { java.io.File(App.instance.filesDir, "blocklist-hosts.txt").delete() }
        }
        // Text recognition no longer uses the GPU; drop the switch and its crash guard once.
        if (sp.contains("ocr_gpu") || sp.contains("gpu_trial") || sp.contains("gpu_crashed")) {
            sp.edit().remove("ocr_gpu").remove("gpu_trial").remove("gpu_crashed").apply()
        }
        if (s("ocr_engine", "") == org.quesel.core.settings.OcrEngine.OLD_QUESEL_OCR) put("ocr_engine", org.quesel.core.settings.OcrEngine.QUESEL_OCR.wire)
        // The single image fallback is now "try the next provider in the order", off by default.
        if (sp.contains("image_fallback")) {
            val old = s("image_fallback", "none")
            if (old != "none" && !sp.contains("image_fallback_on")) put("image_fallback_on", true)
            sp.edit().remove("image_fallback").apply()
        }
    }

    // Search
    val textEngine get() = s("text_engine", "duckduckgo")
    /** Result pages: in the overlay's own WebView ("app") or the default browser as a Custom Tab ("browser"). */
    val resultsInBrowser get() = s("results_in", "app") == "browser"
    /** In-app result pages: block requests to known ad and tracker hosts. */
    val webBlock get() = b("web_block", true)
    val blocklistText get() = s("web_block_urls", "") // one per line, see BlocklistLines
    /** The lists that are on (hosts file, plain host list or `||host^` rules). */
    val blocklistUrls: List<String> get() = blocklistText.lineSequence()
        .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }.distinct().toList()
    val blocklistExtra get() = s("web_block_extra", "") // more hosts to block, one rule per line in the same formats
    val imageEngine get() = s("image_engine", org.quesel.core.net.ImageProvider.GOOGLE.id)
    /** After a failed upload, try the next provider in the order once. Off by default. */
    val imageFallbackOn get() = b("image_fallback_on", false)
    val imageMaxSide get() = i("image_max_side", 1024)
    val imageQuality get() = i("image_quality", 80)

    // History
    val historyOn get() = b("history_on", true)
    val copySensitive get() = b("copy_sensitive", false) // copies hidden in previews and keyboard histories (13+)
    /** Also keep a small JPEG of the selected area with each entry. */
    val historyThumbs get() = b("history_thumbs", false)
    /** Days entries are kept; 0 = never delete by age. */
    val historyKeepDays get() = i("history_days", 30)

    // Translation
    /** Values of the target-language list; the resources array is read once. */
    val targetLanguages: Set<String> by lazy { App.instance.resources.getStringArray(R.array.lang_values).toSet() }
    /** The stored language when the list offers it, otherwise the device's or English. */
    val targetLang get() = org.quesel.core.settings.SettingsSchema.repairTargetLanguage(s("target_lang", ""), targetLanguages, Locale.getDefault().language)
    val translateEngine get() = s("translate_engine", "local")
    val translateFallback get() = s("translate_fallback", "none")
    val libreUrl get() = s("libre_url", "").trimEnd('/')
    val msRegion get() = s("ms_region", "")
    val webKeepCookies get() = b("web_keep_cookies", true)
    val webPageDialogs get() = b("web_page_dialogs", false) // off: result pages' alert/confirm/prompt dialogs are dismissed unseen
    /** Only the explicit search/result hosts and configured servers stay in the in-app WebView. */
    val strictWebHosts get() = b("strict_web_hosts", false)
    // AI (OpenAI-compatible)
    /** Action chips under a selection, in the user's order. */
    val actionOrder get() = s("action_order", "image,chat,read,translate,search_text")
    /** AI chat providers (duckai, brave, ai:<endpoint id>) in the user's order. */
    val chatOrder get() = s("chat_order", "duckai,brave")
    val chatPrompt get() = s("chat_prompt", org.quesel.ui.ChatSites.DEFAULT_PROMPT)
    // Local models
    private fun ocrScriptIds() = runSafely { sp.getStringSet("ocr_scripts", null) }.getOrNull() ?: setOf("latin")
    /** Scripts to read; unknown stored ids are dropped, and none left falls back to Latin. */
    val ocrScriptSet: Set<Script> get() = Script.known(ocrScriptIds()).ifEmpty { setOf(Script.LATIN) }
    val ocrParts: Set<String>? get() = runSafely { sp.getStringSet("ocr_parts", null) }.getOrNull()
    val idleUnloadSec get() = i("idle_unload", 60)
    val threads get() = i("threads", 0) // 0 = auto
    /** ONNX Runtime acceleration; an unknown stored value uses CPU inference. */
    val accel get() = Accel.of(s("accel", Accel.CPU.wire)) ?: Accel.CPU
    // Network
    val offline get() = b("offline", false)
    /** A feature's network policy; a blank, unknown or wrongly typed (ClassCastException) value blocks, as [Policy] promises; not through [s]. */
    fun policy(feature: Feature): Policy = Policy.of(runSafely { sp.getString("net_${feature.key}",
        if (feature == Feature.MODELS) Policy.WIFI.wire else Policy.ANY.wire) }.getOrNull()) ?: Policy.OFF
    val cacheMinutes get() = i("cache_minutes", 30)
    /** How long live translation offers a model after its language has left the screen. */
    val offerSeconds get() = i("live_offer_seconds", 8)

    fun put(k: String, v: Any?) = sp.edit().apply {
        when (v) {
            null -> remove(k); is Boolean -> putBoolean(k, v); is Int -> putInt(k, v)
            is Long -> putLong(k, v); is String -> putString(k, v)
            is Set<*> -> putStringSet(k, v.map { it.toString() }.toSet())
        }
    }.apply()
}
