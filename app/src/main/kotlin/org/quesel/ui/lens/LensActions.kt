package org.quesel.ui.lens

import android.content.Intent
import android.graphics.Rect
import android.text.format.Formatter
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.chip.ChipGroup
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService
import org.quesel.capture.Shot
import org.quesel.core.mt.MtLanguages
import org.quesel.core.net.Feature
import org.quesel.core.ocr.Paragraphs
import org.quesel.core.net.ProviderOrder
import org.quesel.ml.LocalMt
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.net.BlockedException
import org.quesel.net.ConsentNeeded
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.net.Translation
import org.quesel.ui.LensActivity
import org.quesel.ui.LensView
import org.quesel.ui.Opt
import org.quesel.ui.OverlayStyle
import org.quesel.ui.SelectionAreas
import org.quesel.ui.dp
import org.quesel.ui.downloadPrompt
import org.quesel.ui.options
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * The online and translation actions for the current selection or screen: image search, web
 * search, screen translation, the translator chips and the live-translation hand-over.
 */
class LensActions(private val activity: LensActivity) {
    private val lens get() = activity.lens
    private val panel get() = activity.panel
    private val areas get() = activity.areas
    private val frames get() = activity.frames
    private val renderer get() = activity.renderer

    /** Live translation runs in the edge service after this overlay closes (on device only). */
    fun startLiveTranslate() {
        val svc = EdgeService.instance ?: return
        if (!LocalOcr.ready) {
            panel.raise()
            activity.downloadPrompt(LocalOcr.missing(), "Live translation needs on-device text recognition") { startLiveTranslate() }
            return
        }
        val target = Prefs.targetLang
        if (Models.installedPacks().none { it.kindType == org.quesel.core.ml.PackKind.MT }) {
            panel.raise()
            activity.downloadPrompt(LocalMt.suggest(null, target), "Translate live on device") { startLiveTranslate() }
            return
        }
        // The live pill grows out of the floating bar's island; the overlay closes once it shows.
        val island = activity.findViewById<android.view.ViewGroup>(R.id.float_island)
        val handOver = { island.visibility = android.view.View.INVISIBLE; activity.dismiss() }
        val from = if (panel.floatBarShowing() && island.isLaidOut) org.quesel.capture.LiveControl.originOf(island) { handOver() } else null
        if (!EdgeModes.startLiveTranslate(svc, from)) {
            activity.notify(if (EdgeModes.longActive) "A long screenshot is still running" else "Live translation could not start")
            return
        }
        if (from == null) activity.dismiss() else {
            // Post through the activity's main handler so teardown can remove the same message;
            // a View's attach handler is a different Handler and removeCallbacks would miss it.
            activity.liveHandOver?.let { org.quesel.App.main.removeCallbacks(it) }
            val run = Runnable { handOver() }
            activity.liveHandOver = run
            org.quesel.App.main.postDelayed(run, 800)
        }
    }

    /** The translator the On device / Online switch selects (null: the settings' engine chain). */
    fun sourceTranslator(): String? {
        if (!Prefs.showSource) return null
        if (!activity.online) return "local"
        val pref = Prefs.translateEngine.takeIf { it != "local" && Engines.translatorReady(it) }
        return pref ?: Engines.TRANSLATORS.firstOrNull { it != "local" && Engines.translatorReady(it) }
            ?: throw java.io.IOException("No online translator is set up: add a DeepL, Google Cloud or Microsoft key in Settings → Translation, " +
                "or use Google Translate / Google Lens below.")
    }

    /** Whether translating a selection could reach an online translator (the same route [translateText] takes). */
    fun translationMayUpload(): Boolean {
        val chosen = runCatching { sourceTranslator() }.getOrElse { return false } // no translator set up: nothing is sent
        return if (chosen != null) chosen != "local"
        else listOf(Prefs.translateEngine, Prefs.translateFallback).any { it != "local" && it != "none" }
    }

    fun enterTranslate(engine: String? = null) {
        panel.endResults(clearPage = true)
        activity.engineOverride = engine
        activity.translateEngine = engine ?: runCatching { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        activity.gen.next(); activity.busy(false, null); lens.addMode = false
        activity.codeChips.clearAreas(); areas.clear(); activity.selection.syncAreas()
        activity.menu.dismissTextBar(); lens.mode = LensMode.TRANSLATE; panel.syncBar(); activity.syncReading()
        lens.setSelection(null); activity.selection.unreveal(); activity.selectionMenu.hide()
        // Translations are drawn over the screen: the panel only opens by itself when it is always shown.
        if (!activity.sheet.isHideable) panel.show(BottomSheetBehavior.STATE_COLLAPSED)
        activity.reader.withScreenText { all ->
            val blocks = org.quesel.core.ocr.TextLayout.groupBlocks(activity.reader.translatable(all))
            if (blocks.isEmpty()) { activity.reject(); renderer.note("No text found on screen."); panel.raise(); return@withScreenText }
            val f = frames.frame ?: return@withScreenText
            val t0 = android.os.SystemClock.elapsedRealtime()
            val sent0 = Net.sent.get()
            // One overlay per block: a fallback engine after a partial failure reports blocks again.
            val shown = arrayOfNulls<LensView.Overlay>(blocks.size)
            val g = activity.gen.current + 1 // the generation work() is about to start
            activity.work("Translating…", {
                val ov = frames.withPixels { img -> blocks.map { b -> OverlayStyle.overlayFor(img, b, "") } }
                val texts = blocks.map { Paragraphs.paragraph(it.lines) }
                Translation.translate(texts, engine = engine ?: sourceTranslator(), source = activity.translateSource) { i, text ->
                    if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "block $i translated: ${texts[i].length} to ${text.length} chars")
                    val o = ov[i].let { LensView.Overlay(it.rect, text, it.bg, it.fg, it.lineH, it.angle) }
                    org.quesel.App.ui {
                        if (!activity.gen.isCurrent(g) || activity.isDestroyed) return@ui
                        shown[i] = o; lens.overlays = shown.filterNotNull(); lens.showOverlays = true
                        Shot.mark("block ${i + 1}/${blocks.size}")
                    }
                }
            }) { r ->
                r.onSuccess { out ->
                    val from = out.source?.let { Locale(it).displayLanguage } ?: "detected language"
                    val to = Locale(Prefs.targetLang).displayLanguage
                    activity.results.removeAllViews()
                    if (out.engine == "none") {
                        if (LocalOcr.mostlyUnreadable) activity.scriptHint() else renderer.note("The text is already in $to.")
                        translatorChips(null, { e -> enterTranslate(e) }, "Google Lens") { searchImage(null, "google", picked = true) }
                    } else {
                        renderer.status("$from → $to · ${Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine} · ${android.os.SystemClock.elapsedRealtime() - t0} ms · ${Formatter.formatShortFileSize(activity, Net.sent.get() - sent0)} sent")
                        activity.recordHistory(org.quesel.core.history.HistoryKind.TRANSLATE_SCREEN, out.engine,
                            out.texts.joinToString("\n\n"), from = out.source.orEmpty(), to = Prefs.targetLang,
                            thumb = frames.frame?.let { Rect(0, 0, it.width, it.height) })
                        renderer.note("Tap the screen to compare with the original.")
                        translatorChips(out.engine, { e -> lens.overlays = emptyList(); enterTranslate(e) }, "Google Lens") { searchImage(null, "google", picked = true) }
                        renderer.textCard(out.texts.joinToString("\n\n"))
                    }
                }.onFailure { e -> activity.fail(e) { enterTranslate(engine) }
                    translatorChips(engine, { x -> enterTranslate(x) }, "Google Lens") { searchImage(null, "google", picked = true) } }
            }
        }
    }

    /**
     * Uploads the selection (or every selected area when [all]) to [engine] and shows that
     * provider's results in the panel; [q] refines the image search with words where the provider
     * supports it.
     */
    fun searchImage(rect: Rect?, engine: String = Prefs.imageEngine, q: String = "", picked: Boolean = false, all: Boolean = false) {
        val rects = if (all) areas.areas.map { Rect(it.rect) } else listOfNotNull(rect)
        val many = rects.size > 1
        val owner = if (rect != null || all) areas.current else null
        if (!Net.allowed(Feature.IMAGE)) { activity.fail(BlockedException("Image search is disabled in settings")) {}; return }
        val engines = Engines.imageOrder.filter { it != "custom" || Prefs.imageCustomUrl.isNotBlank() }
        panel.showWeb(ResultKind.IMAGE, engines.map { it to Engines.IMAGE_NAMES.getValue(it) }, engine) { e -> searchImage(rect, e, q, picked = true, all = all) }
        org.quesel.ui.Web.cookies("https://lens.google.com") // loads the WebView cookie store on the UI thread
        // An engine that is not set up must fail, not hand the image to the next provider.
        if (engine !in engines) {
            val name = Engines.IMAGE_NAMES[engine] ?: engine
            panel.webError(IllegalStateException(if (engine == "custom") "The custom image search endpoint is not set"
                else "$name is not an available image search provider")) {}
            return
        }
        // Only the next provider, only when the user left the provider to the settings and asked
        // for a fallback. A provider picked from the chips is never extended.
        val fallback = if (!picked && Prefs.imageFallbackOn) ProviderOrder.next(engines, engine) else null
        val tried = listOfNotNull(engine, fallback)
        var consentEngine: String? = null
        val what = if (many) "${rects.size} areas" else "the selection"
        activity.workGuarded(if (q.isBlank()) "Uploading $what to ${Engines.IMAGE_NAMES[engine]}…" else "Searching ${Engines.IMAGE_NAMES[engine]} for $what + “${q.take(40)}”…", { isCurrent ->
            if (!isCurrent()) throw CancellationException("image search superseded")
            val jpeg = if (all) frames.selectionJpeg(null, rects) else frames.selectionJpeg(rect)
            var last: Exception? = null
            for (e in tried) {
                if (!isCurrent()) throw CancellationException("image search superseded")
                try { return@workGuarded Triple(e, Engines.reverseImage(e, jpeg, org.quesel.ui.Web::cookies, org.quesel.ui.Web::storeCookies), jpeg.size) }
                catch (x: ConsentNeeded) { consentEngine = e; throw x }
                catch (x: BlockedException) { throw x } catch (x: Exception) { last = x }
            }
            throw last ?: IllegalStateException("No image search engine enabled")
        }, watch = if (all) areas.areas.toList() else listOfNotNull(owner)) { r ->
            r.onSuccess { (e, url, size) ->
                panel.selectProvider(e)
                // A combined search has no single thumbnail; the text names the area count instead.
                val thumb = rects.singleOrNull()
                activity.recordHistory(if (q.isBlank()) org.quesel.core.history.HistoryKind.IMAGE else org.quesel.core.history.HistoryKind.IMAGE_TEXT,
                    e, if (many && q.isBlank()) "${rects.size} areas" else q, url = Engines.withQuery(e, url, q), thumb = thumb)
                activity.notify("${Engines.IMAGE_NAMES[e]} · ${Formatter.formatShortFileSize(activity, size.toLong())} sent" +
                    if (q.isNotBlank() && !Engines.takesQuery(e)) " · ${Engines.IMAGE_NAMES[e]} cannot add words" else "")
                if (Prefs.resultsInBrowser) { panel.closeWeb(); browserTab(Engines.withQuery(e, url, q)) }
                else {
                    // The pick closure reads the current areas when it is tapped, so resized or
                    // removed areas upload their current regions rather than the ones at page creation.
                    val pageUrl = Engines.withQuery(e, url, q)
                    panel.setPage(ResultKind.IMAGE, engines.map { it to Engines.IMAGE_NAMES.getValue(it) }, e, pageUrl, owner) { x ->
                        if (many) searchImage(null, x, q, picked = true, all = true)
                        else owner?.let { searchImage(it.rect, x, q, picked = true) }
                    }
                    panel.loadWeb(pageUrl)
                }
            }.onFailure { err ->
                if (err is ConsentNeeded) {
                    // Show the provider's consent page; once the user has answered it and the page
                    // moves on, upload again to the same provider with the choice they made.
                    panel.afterConsent = { searchImage(rect, consentEngine ?: engine, q, picked = true, all = all) }
                    panel.loadWeb(err.url)
                } else panel.webError(err) { searchImage(rect, engine, q, picked, all) }
            }
        }
    }

    fun textSearch(q: String, engine: String = Prefs.textEngine) {
        if (q.isBlank()) return
        if (Prefs.textInApp && Prefs.searxUrl.isNotEmpty()) {
            // The cards go into the results column; an open result page would hide them.
            panel.endResults(clearPage = true)
            activity.work("Searching…", { Engines.searxResults(q) }, watch = listOfNotNull(areas.current)) { r ->
                r.onSuccess { list ->
                    val thumb = activity.selectionThumbRect()
                    activity.recordHistory(org.quesel.core.history.HistoryKind.TEXT, "searxng", q,
                        url = Engines.textSearchUrl(q, "searxng"), thumb = thumb)
                    activity.results.removeAllViews(); renderer.section("Results for “${q.take(60)}”")
                    if (list.isEmpty()) renderer.note("No results.")
                    list.forEach { renderer.webResult(it) }
                    panel.show(if (Prefs.resultsFull) BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_HALF_EXPANDED)
                }.onFailure { activity.fail(it) { textSearch(q) } }
            }
            return
        }
        if (!Net.allowed(Feature.SEARCH)) { activity.fail(BlockedException("Web search is disabled in settings")) {}; return }
        val engines = buildList {
            addAll(listOf("duckduckgo" to "DuckDuckGo", "google" to "Google", "bing" to "Bing", "startpage" to "Startpage", "brave" to "Brave"))
            if (Prefs.searxUrl.isNotEmpty()) add("searxng" to "SearXNG")
            if (Prefs.textCustomUrl.isNotEmpty()) add("custom" to "Custom")
            if (none { it.first == engine }) add(0, engine to engine.replaceFirstChar { it.uppercase() })
        }
        val thumb = activity.selectionThumbRect()
        activity.recordHistory(org.quesel.core.history.HistoryKind.TEXT, engine, q,
            url = Engines.textSearchUrl(q, engine), thumb = thumb)
        if (Prefs.resultsInBrowser) { browserTab(Engines.textSearchUrl(q, engine)); return }
        panel.showWeb(ResultKind.TEXT, engines, engine) { e -> textSearch(q, e) }
        val page = Engines.textSearchUrl(q, engine)
        panel.setPage(ResultKind.TEXT, engines, engine, page) { e -> textSearch(q, e) }
        panel.loadWeb(page)
    }

    /** A result page in the default browser (Custom Tab), at the panel's half height where supported. */
    private fun browserTab(url: String) {
        val h = if (Prefs.resultsFull) 0 else (activity.resources.displayMetrics.heightPixels * 0.6f).toInt()
        if (!org.quesel.ui.Web.customTab(activity, url, h)) activity.notify("No browser to open the page")
    }

    fun submitQuery() {
        val query = activity.queryField
        val q = query.text?.toString()?.trim().orEmpty()
        (activity.getSystemService(InputMethodManager::class.java)).hideSoftInputFromWindow(query.windowToken, 0)
        // The search field searches the web; AI actions take the selection from their own chips.
        // A region and words: search by the image, refined with the words (like the system lens).
        if (activity.selRect != null && q.isNotEmpty() && Net.allowed(Feature.IMAGE)) searchImage(activity.selRect, q = q)
        else if (q.isNotEmpty()) textSearch(listOfNotNull(activity.selText?.take(200)?.takeIf { activity.selRect != null }, q).joinToString(" "))
        else activity.selText?.takeIf { activity.selRect != null && it.isNotBlank() }?.let { textSearch(it.take(200)) }
    }

    fun translateText(t: String, engine: String? = null) {
        activity.engineOverride = engine
        activity.translateEngine = engine ?: runCatching { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        val sent0 = Net.sent.get()
        activity.work("Translating…", { Translation.translate(listOf(t), engine = engine ?: sourceTranslator(), source = activity.translateSource) },
            watch = listOfNotNull(areas.current)) { r ->
            r.onSuccess { out ->
                if (out.engine != "none") {
                    val thumb = activity.selectionThumbRect()
                    activity.recordHistory(org.quesel.core.history.HistoryKind.TRANSLATE, out.engine, out.texts[0],
                        from = out.source.orEmpty(), to = Prefs.targetLang, thumb = thumb)
                }
                activity.results.removeAllViews()
                renderer.section("Translation" + (out.source?.let { " from ${Locale(it).displayLanguage}" } ?: ""))
                renderer.status("${Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine} · ${Formatter.formatShortFileSize(activity, Net.sent.get() - sent0)} sent")
                renderer.textCard(out.texts[0])
                translatorChips(out.engine, { e -> translateText(t, e) }, "Google Translate (web)") { translateWeb(t) }
            }.onFailure { activity.fail(it) { translateText(t, engine) } }
            if (r.isFailure) translatorChips(engine, { e -> translateText(t, e) }, "Google Translate (web)") { translateWeb(t) }
        }
    }

    /** "Translate with" chips: every translator that is set up, plus one keyless web option. */
    private fun translatorChips(current: String?, pick: (String) -> Unit, webLabel: String, web: () -> Unit) {
        val group = ChipGroup(activity).apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(4) } }
        val ready = Engines.TRANSLATORS.filter { Engines.translatorReady(it) }
        val items = ready.mapTo(ArrayList<Opt>(ready.size + 1)) { e -> Opt.Toggle(Engines.TRANSLATOR_NAMES.getValue(e), null, e == current) { if (e != current) pick(e) } }
        items += Opt.Action(webLabel, R.drawable.ic_open, web)
        if (ready.size == 1) items += Opt.Action("Set up DeepL, Google or Microsoft…") { activity.openSettings() }
        group.options(activity, items)
        renderer.section("Translate with"); activity.results.addView(group)
    }

    fun translateWeb(t: String) {
        if (!Net.allowed(Feature.TRANSLATE)) { activity.fail(BlockedException("Online translation is disabled in settings")) {}; return }
        val url = Engines.translateWebUrl(t, Prefs.targetLang)
        val thumb = activity.selectionThumbRect()
        activity.recordHistory(org.quesel.core.history.HistoryKind.TRANSLATE, "gt", t, url = url,
            to = Prefs.targetLang, thumb = thumb)
        panel.showWeb(ResultKind.TRANSLATE, listOf("gt" to "Google Translate"), "gt") {}
        panel.setPage(ResultKind.TRANSLATE, listOf("gt" to "Google Translate"), "gt", url) {}
        panel.loadWeb(url)
    }
}
