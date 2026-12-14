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
import org.quesel.runSafely
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService
import org.quesel.capture.LivePublisher
import org.quesel.capture.Shot
import org.quesel.core.mt.MtLanguages
import org.quesel.core.net.Feature
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.SearchPlan
import org.quesel.core.ocr.Paragraphs
import org.quesel.core.net.ProviderOrder
import org.quesel.core.net.TranslationPlan
import org.quesel.core.net.TranslationRoute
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
            activity.downloadPrompt(LocalOcr.missing(), activity.getString(R.string.ov_live_translation_needs_ocr)) { startLiveTranslate() }
            return
        }
        val target = Prefs.targetLang
        if (Models.installedPacks().none { it.kindType == org.quesel.core.ml.PackKind.MT }) {
            panel.raise()
            activity.downloadPrompt(LocalMt.suggest(null, target), activity.getString(R.string.ov_translate_live_on_device)) { startLiveTranslate() }
            return
        }
        // The live pill grows out of the floating bar's island; the overlay closes once it shows.
        val island = activity.findViewById<android.view.ViewGroup>(R.id.float_island)
        val handOver = { island.visibility = android.view.View.INVISIBLE; activity.dismiss() }
        val from = if (panel.floatBarShowing() && island.isLaidOut) org.quesel.capture.LiveControl.originOf(island) { handOver() } else null
        if (!EdgeModes.startLiveTranslate(svc, from)) {
            activity.notify(activity.getString(if (EdgeModes.longActive) R.string.ov_long_screenshot_running else R.string.ov_live_translation_could_not_start))
            return
        }
        if (from == null) activity.dismiss() else {
            // One pending hand-over: a second start replaces the first (as before), and the
            // overlay's root removes it at teardown.
            activity.liveHandOver?.let { activity.workRoot.remove(it) }
            activity.liveHandOver = activity.workRoot.postDelayed(800) { handOver() }
        }
    }

    /** The translator the On device / Online switch selects (null: the settings' engine chain). */
    fun sourceTranslator(): String? {
        if (!Prefs.showSource) return null
        if (!activity.online) return TranslationRoute.LOCAL
        val ready = Engines.TRANSLATORS.filter { Engines.translatorReady(it) }
        return TranslationRoute.switch(true, true, Prefs.translateEngine, ready)
            ?: throw java.io.IOException(activity.getString(R.string.ov_no_online_translator))
    }

    /** The engine a run uses: the latest chip pick, or the switch (the settings' chain when hidden). */
    private fun routeEngine(): String? {
        val route = activity.translationRoute
        if (route.picked != null) return route.picked
        val ready = Engines.TRANSLATORS.filter { Engines.translatorReady(it) }
        val engine = route.engine(Prefs.showSource, activity.online, Prefs.translateEngine, ready)
        if (engine == null && Prefs.showSource && activity.online) {
            throw java.io.IOException(activity.getString(R.string.ov_no_online_translator))
        }
        return engine
    }

    /** Whether translating a selection could reach an online translator (the same route [translateText] takes). */
    fun translationMayUpload(): Boolean {
        // A chip pick wins over the switch, as in [routeEngine]: a picked online engine uploads.
        val chosen = activity.translationRoute.picked
            ?: runSafely { sourceTranslator() }.getOrElse { return false } // no translator set up: nothing is sent
        return if (chosen != null) chosen != "local"
        else listOf(Prefs.translateEngine, Prefs.translateFallback).any { it != "local" && it != "none" }
    }

    /**
     * The plan the current translation route resolves to now, or null when it cannot be kept: an
     * online engine the user removed, or the settings' chain when it may upload.
     */
    fun currentTranslationPlan(): TranslationPlan? {
        val engine = runSafely { routeEngine() }
        return if (engine.isSuccess) planOf(engine.getOrNull()) else null
    }

    /** The plan that runs [engine] (null: the current route); null when it cannot be kept safely. */
    private fun planOf(engine: String?): TranslationPlan? = when {
        engine == TranslationRoute.LOCAL -> TranslationPlan.Local
        engine != null -> TranslationPlan.Provider(engine).takeIf { Engines.translatorReady(it.id) }
        translationMayUpload() -> null
        else -> TranslationPlan.Settings
    }

    fun enterTranslate(engine: String? = null) {
        panel.endResults(clearPage = true)
        activity.translationRoute.pick(engine)
        activity.translateEngine = engine ?: runSafely { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        activity.gen.next(); activity.busy(false, null); lens.addMode = false
        activity.codeChips.clearAreas(); areas.clear(); activity.selection.syncAreas()
        activity.menu.dismissTextBar(); lens.modes = lens.modes.copy(translate = true); panel.syncBar(); activity.syncReading()
        lens.setSelection(null); activity.selection.unreveal(); activity.selectionMenu.hide()
        // Translations are drawn over the screen: the panel only opens by itself when it is always shown.
        if (!activity.sheet.isHideable) panel.show(BottomSheetBehavior.STATE_COLLAPSED)
        activity.reader.withScreenText { all ->
            val lines = activity.reader.translatable(all)
            if (lines.isEmpty()) { activity.reject(); renderer.note(activity.getString(R.string.ov_no_text_found)); panel.raise(); return@withScreenText }
            val f = frames.frame ?: return@withScreenText
            val t0 = android.os.SystemClock.elapsedRealtime()
            val sentBytes = java.util.concurrent.atomic.AtomicLong() // this translation's own uploads
            activity.work(activity.getString(R.string.ov_translating), { w -> Net.countSent(sentBytes) {
                val (blocks, ov) = frames.withPixels { img ->
                    OverlayStyle.blocks(img, lines).let { bs -> bs to bs.map { b -> OverlayStyle.overlayFor(img, b, "") } }
                }
                // Blocks that finish within one display frame share one overlay publish, and the
                // run's final set (including a fallback engine's) is shown exactly once.
                val shown = LivePublisher(blocks.size, { !w.isCancelled && !activity.isDestroyed },
                    { lens.postOnAnimation(it) }) { list ->
                    lens.overlays = list
                    if (!lens.showOverlays) lens.showOverlays = true
                }
                val texts = blocks.map { Paragraphs.paragraph(it.lines) }
                val out = try {
                    Translation.translate(texts, engine = routeEngine(), source = activity.translateSource,
                        cancelled = { w.isCancelled }, retract = shown::reset, each = { i, text ->
                        if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "block $i translated: ${texts[i].length} to ${text.length} chars")
                        shown.publish(i, ov[i].withText(text))
                        Shot.mark("block ${i + 1}/${blocks.size}")
                    })
                } finally { shown.finishAndShow() }
                out
            } }) { r ->
                r.onSuccess { out ->
                    val to = Locale(Prefs.targetLang).displayLanguage
                    activity.results.removeAllViews()
                    if (out.engine == "none") {
                        if (activity.reader.mostlyUnreadable()) activity.scriptHint() else renderer.note(activity.getString(R.string.ov_already_in_language, to))
                        translatorChips(null, { e -> enterTranslate(e) }, activity.getString(R.string.ov_google_lens)) { searchImage(null, "google", picked = true) }
                    } else {
                        // The languages are the panel's own selectors (the detected source when on
                        // Auto): changing either side translates the screen again.
                        LanguageSelector.horizontal(activity.results).bind(activity.translateSource ?: out.source, Prefs.targetLang,
                            onSource = { activity.menu.showLanguagePicker(initialTarget = false) },
                            onTarget = { activity.menu.showLanguagePicker(initialTarget = true) })
                        renderer.status(activity.getString(R.string.ov_translation_screen_status,
                            Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine, android.os.SystemClock.elapsedRealtime() - t0,
                            Formatter.formatShortFileSize(activity, sentBytes.get())))
                        activity.recordHistory(org.quesel.core.history.HistoryKind.TRANSLATE_SCREEN, out.engine,
                            out.texts.joinToString("\n\n"), from = out.source.orEmpty(), to = Prefs.targetLang)
                        renderer.note(activity.getString(R.string.ov_tap_compare))
                        translatorChips(out.engine, { e -> lens.overlays = emptyList(); enterTranslate(e) }, activity.getString(R.string.ov_google_lens)) { searchImage(null, "google", picked = true) }
                        renderer.textCard(out.texts.joinToString("\n\n"))
                    }
                }.onFailure { e -> activity.fail(e) { enterTranslate(activity.translationRoute.picked) }
                    translatorChips(engine, { x -> enterTranslate(x) }, activity.getString(R.string.ov_google_lens)) { searchImage(null, "google", picked = true) } }
            }
        }
    }
    /**
     * Uploads the selection (or every selected area when [all]) to [engine] and shows that
     * provider's results in the panel; [q] refines the image search with words where the provider
     * supports it.
     */
    fun searchImage(rect: Rect?, engine: String = Prefs.imageEngine, q: String = "", picked: Boolean = false, all: Boolean = false) {
        panel.consent.clear()
        val rects = if (all) areas.selected.map { Rect(it.rect) } else listOfNotNull(rect)
        if (rects.isEmpty()) return
        val many = rects.size > 1
        val owner = if (rect != null || all) areas.current else null
        if (!Net.allowed(Feature.IMAGE)) { activity.fail(BlockedException(activity.getString(R.string.ov_image_search_disabled))) {}; return }
        val engines = Engines.imageOrder.filter { it != "custom" || Prefs.imageCustomUrl.isNotBlank() }
        panel.showWeb(ResultKind.IMAGE, engines.map { it to Engines.IMAGE_NAMES.getValue(it) }, engine) { e -> searchImage(rect, e, q, picked = true, all = all) }
        // Load the WebView cookie store on the UI thread for the picked provider, so a consent
        // choice stored for it is there when the page opens.
        cookieUrl(engine)?.let(org.quesel.ui.Web::cookies)
        // An engine that is not set up must fail, not hand the image to the next provider.
        if (engine !in engines) {
            val name = Engines.IMAGE_NAMES[engine] ?: engine
            panel.webError(IllegalStateException(if (engine == "custom") activity.getString(R.string.ov_custom_endpoint_not_set)
                else activity.getString(R.string.ov_provider_unavailable, name))) {}
            return
        }
        // Only the next provider, only when the user left the provider to the settings and asked
        // for a fallback. A provider picked from the chips is never extended.
        val fallback = if (!picked && Prefs.imageFallbackOn) ProviderOrder.next(engines, engine) else null
        val tried = listOfNotNull(engine, fallback)
        var consentEngine: String? = null
        val what = if (many) activity.resources.getQuantityString(R.plurals.ov_areas, rects.size, rects.size) else activity.getString(R.string.ov_the_selection)
        activity.workGuarded(if (q.isBlank()) activity.getString(R.string.ov_uploading_to, what, Engines.IMAGE_NAMES[engine])
                else activity.getString(R.string.ov_searching_provider, Engines.IMAGE_NAMES[engine], what, q.take(40)), { isCurrent ->
            if (!isCurrent()) throw CancellationException("image search superseded")
            val jpeg = if (all) frames.selectionJpeg(null, rects) else frames.selectionJpeg(rect)
            // What the providers really put on the wire: a cached answer sends nothing.
            val sent0 = Net.sentByThisThread()
            var last: Exception? = null
            for (e in tried) {
                if (!isCurrent()) throw CancellationException("image search superseded")
                try { return@workGuarded Triple(e, Engines.reverseImage(e, jpeg, org.quesel.ui.Web::cookies, org.quesel.ui.Web::storeCookies), Net.sentByThisThread() - sent0) }
                catch (x: ConsentNeeded) { consentEngine = e; throw x }
                catch (x: BlockedException) { throw x } catch (x: Exception) { last = x }
            }
            throw last ?: IllegalStateException(activity.getString(R.string.ov_no_image_engine))
        }, watch = if (all) areas.selected else listOfNotNull(owner)) { r ->
            r.onSuccess { (e, url, size) ->
                panel.selectProvider(e)
                // A combined search has no single thumbnail; the text names the area count instead.
                val thumb = rects.singleOrNull()
                activity.recordHistory(if (q.isBlank()) org.quesel.core.history.HistoryKind.IMAGE else org.quesel.core.history.HistoryKind.IMAGE_TEXT,
                    e, if (many && q.isBlank()) activity.resources.getQuantityString(R.plurals.ov_areas, rects.size, rects.size) else q,
                    url = Engines.withQuery(e, url, q), thumb = thumb)
                activity.notify(if (q.isNotBlank() && !Engines.takesQuery(e))
                        activity.getString(R.string.ov_sent_notice_no_words, Engines.IMAGE_NAMES[e], Formatter.formatShortFileSize(activity, size), Engines.IMAGE_NAMES[e])
                    else activity.getString(R.string.ov_sent_notice, Engines.IMAGE_NAMES[e], Formatter.formatShortFileSize(activity, size)))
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
                    // moves on, upload again to the same provider with the choice they made. The
                    // ticket dies with another search, provider, selection or page.
                    panel.consent.issue(consentEngine ?: engine, areas.current) {
                        searchImage(rect, consentEngine ?: engine, q, picked = true, all = all)
                    }
                    panel.loadWeb(err.url)
                } else panel.webError(err) { searchImage(rect, engine, q, picked, all) }
            }
        }
    }

    /** The page whose cookies the picked image provider uses; null when there is none to warm. */
    private fun cookieUrl(engine: String): String? = when (ImageProvider.of(engine)) {
        ImageProvider.GOOGLE -> "https://lens.google.com"
        ImageProvider.BING -> "https://www.bing.com"
        ImageProvider.YANDEX -> "https://yandex.com"
        ImageProvider.TINEYE -> "https://tineye.com"
        ImageProvider.CUSTOM -> Prefs.imageCustomUrl.takeIf { it.isNotBlank() }
        null -> null
    }

    fun textSearch(q: String, engine: String = Prefs.textEngine) {
        if (q.isBlank()) return
        if (!Net.allowed(Feature.SEARCH)) { activity.fail(BlockedException(activity.getString(R.string.ov_web_search_disabled))) {}; return }
        val searx = Prefs.searxUrl // read once: the request and the history entry name the same server
        if (Prefs.textInApp && searx.isNotEmpty()) {
            // The cards go into the results column; an open result page would hide them.
            panel.endResults(clearPage = true)
            activity.work(activity.getString(R.string.ov_searching), { Engines.searxResults(q, searx) }, watch = listOfNotNull(areas.current)) { r ->
                r.onSuccess { list ->
                    val thumb = activity.selectionThumbRect()
                    activity.recordHistory(org.quesel.core.history.HistoryKind.TEXT, "searxng", q,
                        url = Engines.searxPage(q, searx), thumb = thumb)
                    activity.results.removeAllViews(); renderer.section(activity.getString(R.string.ov_results_for, q.take(60)))
                    if (list.isEmpty()) renderer.note(activity.getString(R.string.ov_no_results))
                    list.forEach { renderer.webResult(it) }
                    panel.show(if (Prefs.resultsFull) BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_HALF_EXPANDED)
                }.onFailure { activity.fail(it) { textSearch(q) } }
            }
            return
        }
        val engines = buildList {
            addAll(listOf("duckduckgo" to activity.getString(R.string.ov_duckduckgo),
                "google" to activity.getString(R.string.ov_google), "bing" to activity.getString(R.string.ov_bing),
                "startpage" to activity.getString(R.string.ov_startpage), "brave" to activity.getString(R.string.ov_brave)))
            if (Prefs.searxUrl.isNotEmpty()) add("searxng" to activity.getString(R.string.ov_searxng))
            if (Prefs.textCustomUrl.isNotEmpty()) add("custom" to activity.getString(R.string.ov_custom))
            if (none { it.first == engine }) add(0, engine to engine.replaceFirstChar { it.uppercase() })
        }
        val page = activity.textSearchPage(q, engine) ?: return // not set up: said so, nothing sent
        val thumb = activity.selectionThumbRect()
        activity.recordHistory(org.quesel.core.history.HistoryKind.TEXT, page.provider.id, q,
            url = page.url, thumb = thumb)
        if (Prefs.resultsInBrowser) { browserTab(page.url); return }
        // History, the page and the chip row all name the provider that really answers.
        panel.showWeb(ResultKind.TEXT, engines, page.provider.id) { e -> textSearch(q, e) }
        panel.setPage(ResultKind.TEXT, engines, page.provider.id, page.url) { e -> textSearch(q, e) }
        panel.loadWeb(page.url)
    }

    /** Sends the field's words or selected text through [searchPlan]. */
    fun submitQuery() {
        val query = activity.queryField
        val q = query.text?.toString()?.trim().orEmpty()
        (activity.getSystemService(InputMethodManager::class.java)).hideSoftInputFromWindow(query.windowToken, 0)
        // The search field searches the web; AI actions take the selection from their own chips.
        when (val plan = activity.searchPlan(q)) {
            is SearchPlan.Image -> activity.selRect?.let { searchImage(it, plan.provider, q) }
            is SearchPlan.Text -> textSearch(listOfNotNull(
                activity.selText?.take(200)?.takeIf { plan.includesSelection }, q.takeIf { plan.includesWords },
            ).joinToString(" "), plan.provider)
            SearchPlan.None -> Unit
        }
    }

    /** A result page in the default browser (Custom Tab), at the panel's half height where supported. */
    private fun browserTab(url: String) {
        val h = if (Prefs.resultsFull) 0 else (activity.resources.displayMetrics.heightPixels * 0.6f).toInt()
        if (!org.quesel.ui.Web.customTab(activity, url, h)) activity.notify(activity.getString(R.string.ov_no_browser_page))
    }

    fun translateText(t: String, engine: String? = null) {
        activity.translationRoute.pick(engine)
        activity.translateEngine = engine ?: runSafely { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        // Remember the route this run takes, so an interruption can decide whether it may resume.
        areas.current?.translationPlan = currentTranslationPlan()
        val sentBytes = java.util.concurrent.atomic.AtomicLong() // this translation's own uploads
        activity.work(activity.getString(R.string.ov_translating), { w ->
            Net.countSent(sentBytes) { Translation.translate(listOf(t), engine = routeEngine(), source = activity.translateSource, cancelled = { w.isCancelled }) }
        },
            watch = listOfNotNull(areas.current)) { r ->
            r.onSuccess { out ->
                if (out.engine != "none") {
                    val thumb = activity.selectionThumbRect()
                    activity.recordHistory(org.quesel.core.history.HistoryKind.TRANSLATE, out.engine, out.texts[0],
                        from = out.source.orEmpty(), to = Prefs.targetLang, thumb = thumb)
                }
                activity.results.removeAllViews()
                // The source and target selectors: changing either side runs the translation again.
                LanguageSelector.horizontal(activity.results).bind(
                    activity.translateSource ?: out.source, Prefs.targetLang,
                    onSource = { activity.menu.showLanguagePicker(initialTarget = false) { translateText(t, activity.translationRoute.picked) } },
                    onTarget = { activity.menu.showLanguagePicker(initialTarget = true) { translateText(t, activity.translationRoute.picked) } },
                )
                renderer.status(activity.getString(R.string.ov_sent_notice,
                    Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine, Formatter.formatShortFileSize(activity, sentBytes.get())))
                renderer.textCard(out.texts[0])
                translatorChips(out.engine, { e -> translateText(t, e) }, activity.getString(R.string.ov_google_translate_web)) { translateWeb(t) }
                activity.menu.syncLanguage()
            }.onFailure { activity.fail(it) { translateText(t, activity.translationRoute.picked) } }
            if (r.isFailure) translatorChips(activity.translationRoute.picked, { e -> translateText(t, e) }, activity.getString(R.string.ov_google_translate_web)) { translateWeb(t) }
        }
    }

    /** "Translate with" chips: every translator that is set up, plus one keyless web option. */
    private fun translatorChips(current: String?, pick: (String) -> Unit, webLabel: String, web: () -> Unit) {
        val group = ChipGroup(activity).apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(4) } }
        val ready = Engines.TRANSLATORS.filter { Engines.translatorReady(it) }
        val items = ready.mapTo(ArrayList<Opt>(ready.size + 1)) { e -> Opt.Toggle(Engines.TRANSLATOR_NAMES.getValue(e), null, e == current) { if (e != current) pick(e) } }
        items += Opt.Action(webLabel, R.drawable.ic_open, web)
        if (ready.size == 1) items += Opt.Action(activity.getString(R.string.ov_set_up_translators)) { activity.openSettings() }
        group.options(activity, items)
        renderer.section(activity.getString(R.string.ov_translate_with)); activity.results.addView(group)
    }

    fun translateWeb(t: String) {
        if (!Net.allowed(Feature.TRANSLATE)) { activity.fail(BlockedException(activity.getString(R.string.ov_online_translation_disabled))) {}; return }
        val url = Engines.translateWebUrl(t, Prefs.targetLang)
        val thumb = activity.selectionThumbRect()
        activity.recordHistory(org.quesel.core.history.HistoryKind.TRANSLATE, "gt", t, url = url,
            to = Prefs.targetLang, thumb = thumb)
        panel.showWeb(ResultKind.TRANSLATE, listOf("gt" to activity.getString(R.string.ov_google_translate)), "gt") {}
        panel.setPage(ResultKind.TRANSLATE, listOf("gt" to activity.getString(R.string.ov_google_translate)), "gt", url) {}
        panel.loadWeb(url)
    }
}
