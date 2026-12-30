package org.quesel.ui.lens

import android.content.Intent
import android.graphics.Rect
import android.text.format.Formatter
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService
import org.quesel.capture.LivePublisher
import org.quesel.capture.Shot
import org.quesel.core.mt.MtLanguages
import org.quesel.core.net.Feature
import org.quesel.core.net.OwnSearch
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
import org.quesel.net.SearchList
import org.quesel.net.Translation
import org.quesel.ui.LensActivity
import org.quesel.ui.scriptHint
import org.quesel.ui.LensView
import org.quesel.ui.Opt
import org.quesel.ui.OverlayStyle
import org.quesel.ui.SelectionAreas
import org.quesel.ui.downloadPrompt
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
            val lacking = java.util.concurrent.ConcurrentHashMap<org.quesel.ml.NeedsModelException, Int>()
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
                    }, lacks = { e, left -> lacking[e] = left.sumOf { texts[it].length } })
                } finally { shown.finishAndShow() }
                out
            } }) { r ->
                r.onSuccess { out ->
                    // Part of the screen is in a language without a model; the rest is translated.
                    lacking.maxByOrNull { it.value }?.takeIf { it.value >= WORTH }?.key?.let { e ->
                        activity.notify(e.message.orEmpty(), activity.getString(R.string.set_download)) { activity.fail(e) { enterTranslate(activity.translationRoute.picked) } }
                    }
                    val to = Locale(Prefs.targetLang).displayLanguage
                    activity.results.removeAllViews()
                    if (out.engine == "none") {
                        if (activity.reader.mostlyUnreadable()) activity.scriptHint()
                        else if (out.unsure) {
                            LanguageSelector.horizontal(activity.results).bind(activity.translateSource, Prefs.targetLang,
                                onSource = { activity.menu.showLanguagePicker(initialTarget = false) }, onTarget = { activity.menu.showLanguagePicker(initialTarget = true) })
                            renderer.note(activity.getString(R.string.ov_language_unsure))
                        } else renderer.note(activity.getString(R.string.ov_already_in_language, to))
                        translatorChoice(null, { e -> enterTranslate(e) }, activity.getString(R.string.ov_google_lens)) { searchImage(ImageSearchRequest.WholeScreen, "google", picked = true) }
                    } else {
                        // The languages are the panel's own selectors (the detected source when on
                        // Auto): changing either side translates the screen again.
                        LanguageSelector.horizontal(activity.results).bind(activity.translateSource ?: out.source, Prefs.targetLang,
                            onSource = { activity.menu.showLanguagePicker(initialTarget = false) },
                            onTarget = { activity.menu.showLanguagePicker(initialTarget = true) })
                        renderer.answered(activity.getString(R.string.ov_translation_screen_status,
                            Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine, android.os.SystemClock.elapsedRealtime() - t0,
                            Formatter.formatShortFileSize(activity, sentBytes.get())))
                        activity.recordHistory(org.quesel.core.history.HistoryKind.TRANSLATE_SCREEN, out.engine,
                            out.texts.joinToString("\n\n"), from = out.source.orEmpty(), to = Prefs.targetLang)
                        renderer.note(activity.getString(R.string.ov_tap_compare))
                        translatorChoice(out.engine, { e -> lens.overlays = emptyList(); enterTranslate(e) }, activity.getString(R.string.ov_google_lens)) { searchImage(ImageSearchRequest.WholeScreen, "google", picked = true) }
                        renderer.textCard(out.texts.joinToString("\n\n"))
                    }
                }.onFailure { e -> activity.fail(e) { enterTranslate(activity.translationRoute.picked) }
                    translatorChoice(engine, { x -> enterTranslate(x) }, activity.getString(R.string.ov_google_lens)) { searchImage(ImageSearchRequest.WholeScreen, "google", picked = true) } }
            }
        }
    }
    private val imageSearch = ImageSearch(activity)

    /** Uploads the requested selection(s) or the whole screen to [engine] and shows its results. */
    fun searchImage(request: ImageSearchRequest, engine: String = Prefs.imageEngine, q: String = "", picked: Boolean = false) =
        imageSearch.run(request, engine, q, picked)

    fun textSearch(q: String, engine: String = Prefs.textEngine) {
        if (q.isBlank()) return
        if (!Net.allowed(Feature.SEARCH)) { activity.fail(BlockedException(activity.getString(R.string.ov_web_search_disabled))) {}; return }
        val page = activity.textSearchPage(q, engine) ?: return // not set up: said so, nothing sent
        val engines = SearchList.WEB.offered(page.provider)
        page.own?.takeIf { it.inApp }?.let { return searchInApp(q, it, page.url, engines) }
        val thumb = activity.selectionThumbRect()
        activity.recordHistory(org.quesel.core.history.HistoryKind.TEXT, page.provider, q,
            url = page.url, thumb = thumb)
        if (Prefs.resultsInBrowser) { browserTab(page.url); return }
        // History, the page and the chip row all name the provider that really answers.
        panel.showWeb(ResultKind.TEXT, engines, page.provider) { e -> textSearch(q, e) }
        panel.setPage(ResultKind.TEXT, engines, page.provider, page.url) { e -> textSearch(q, e) }
        panel.loadWeb(page.url)
    }

    /** The results of a SearXNG server as cards under the provider row; its page is never opened. */
    private fun searchInApp(q: String, server: OwnSearch, page: String, engines: List<Pair<String, String>>) {
        panel.unloadChatPage()
        panel.cardPanel(ResultKind.TEXT, server.id, engines) { e -> textSearch(q, e) }
        activity.work(activity.getString(R.string.ov_searching), { Engines.searxResults(q, server.url) }, watch = listOfNotNull(areas.current)) { r ->
            r.onSuccess { list ->
                val thumb = activity.selectionThumbRect()
                activity.recordHistory(org.quesel.core.history.HistoryKind.TEXT, server.id, q, url = page, thumb = thumb)
                activity.results.removeAllViews(); renderer.section(activity.getString(R.string.ov_results_for, q.take(60)))
                if (list.isEmpty()) renderer.note(activity.getString(R.string.ov_no_results))
                list.forEach { renderer.webResult(it) }
            }.onFailure { activity.fail(it) { textSearch(q, server.id) } }
        }
    }

    /** Sends the field's words or selected text through [searchPlan]. */
    fun submitQuery() {
        val query = activity.queryField
        activity.syncSearchHint()
        val q = query.text?.toString()?.trim().orEmpty()
        (activity.getSystemService(InputMethodManager::class.java)).hideSoftInputFromWindow(query.windowToken, 0)
        if (panel.native.ask(q)) return
        // The search field searches the web; AI actions take the selection from their own chips.
        when (val plan = activity.searchPlan(q)) {
            is SearchPlan.Image -> activity.selRect?.let { searchImage(ImageSearchRequest.Region(it), plan.provider, q) }
            is SearchPlan.Text -> textSearch(listOfNotNull(
                activity.selText?.take(200)?.takeIf { plan.includesSelection }, q.takeIf { plan.includesWords },
            ).joinToString(" "), plan.provider)
            is SearchPlan.Blocked -> activity.fail(BlockedException(searchBlockedMessage(activity, plan))) {}
            is SearchPlan.NotConfigured ->
                if (plan.image) activity.selRect?.let { searchImage(ImageSearchRequest.Region(it), plan.provider, q) }
                else textSearch(listOfNotNull(activity.selText?.take(200), q.takeIf { it.isNotBlank() }).joinToString(" "), plan.provider)
            SearchPlan.None -> Unit
        }
    }

    /** A result page in the default browser (Custom Tab), at the panel's half height where supported. */
    internal fun browserTab(url: String) {
        val h = if (Prefs.resultsFull) 0 else (activity.resources.displayMetrics.heightPixels * 0.6f).toInt()
        if (!org.quesel.ui.Web.customTab(activity, url, h)) activity.notify(activity.getString(R.string.ov_no_browser_page))
    }

    fun translateText(t: String, engine: String? = null) {
        activity.translationRoute.pick(engine)
        activity.translateEngine = engine ?: runSafely { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        // Remember the route this run takes, so an interruption can decide whether it may resume.
        areas.current?.translationPlan = currentTranslationPlan()
        val sentBytes = java.util.concurrent.atomic.AtomicLong() // this translation's own uploads
        // A word alone does not tell its language; the text around it does.
        val around = (activity.reader.lines ?: activity.reader.appLines()).orEmpty().map { it.text }
        activity.work(activity.getString(R.string.ov_translating), { w ->
            Net.countSent(sentBytes) { Translation.translate(listOf(t), engine = routeEngine(), source = activity.translateSource, context = around, cancelled = { w.isCancelled }, asked = true) }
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
                if (out.unsure) renderer.note(activity.getString(R.string.ov_language_unsure))
                else if (out.engine == "none") renderer.note(activity.getString(R.string.ov_already_in_language, Locale(Prefs.targetLang).displayLanguage))
                else renderer.answered(activity.getString(R.string.ov_sent_notice,
                    Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine, Formatter.formatShortFileSize(activity, sentBytes.get())))
                renderer.textCard(out.texts[0])
                translatorChoice(out.engine, { e -> translateText(t, e) }, activity.getString(R.string.ov_google_translate_web)) { translateWeb(t) }
                activity.menu.syncLanguage()
            }.onFailure { activity.fail(it) { translateText(t, activity.translationRoute.picked) } }
            if (r.isFailure) translatorChoice(activity.translationRoute.picked, { e -> translateText(t, e) }, activity.getString(R.string.ov_google_translate_web)) { translateWeb(t) }
        }
    }

    /** "Translate with": every translator that is set up, plus one keyless web option. */
    private fun translatorChoice(current: String?, pick: (String) -> Unit, webLabel: String, web: () -> Unit) {
        val ready = Engines.TRANSLATORS.filter { Engines.translatorReady(it) }
        val items = ready.mapTo(ArrayList(ready.size + 2)) { e -> Provider(e, Opt.Toggle(Engines.TRANSLATOR_NAMES.getValue(e), null, e == current) { if (e != current) pick(e) }) }
        items += Provider("gt", Opt.Action(webLabel, null, web))
        if (ready.size == 1) items += Provider(null, Opt.Action(activity.getString(R.string.ov_set_up_translators), R.drawable.ic_settings) { activity.openSettings() })
        renderer.section(activity.getString(R.string.ov_translate_with))
        val row = activity.layoutInflater.inflate(R.layout.provider_row, activity.results, false)
        row.findViewById<ViewGroup>(R.id.provider_row).providerRow(ResultKind.TRANSLATE, items)
        activity.results.addView(row)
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

    private companion object {
        /** So many characters in a language without a model are a sentence rather than a name. */
        const val WORTH = 40
    }
}
