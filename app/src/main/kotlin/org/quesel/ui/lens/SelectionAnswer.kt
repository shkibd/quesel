package org.quesel.ui.lens

import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.AutomaticTranslation
import org.quesel.core.net.Feature
import org.quesel.core.net.TranslationPlan
import org.quesel.core.ocr.OcrUploadPolicy
import org.quesel.core.ocr.TextLine
import org.quesel.core.vision.CloudCrop
import org.quesel.net.CloudOcr
import org.quesel.ml.Code
import org.quesel.ml.LocalOcr
import org.quesel.ml.Qr
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import org.quesel.ui.scriptHint
import org.quesel.ui.downloadPrompt
import org.quesel.ui.dp
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture

/**
 * The answer for one selection: the text/QR read, the online/on-device choice, history-free
 * results, and the smart-selection tap that refines the square to the object under the finger.
 */
class SelectionAnswer(private val activity: LensActivity, private val selection: SelectionController) {
    private val lens get() = activity.lens
    private val panel get() = activity.panel
    private val areas get() = activity.areas
    private val frames get() = activity.frames
    private val renderer get() = activity.renderer
    private val reader get() = activity.reader

    /** The automatic translation or web search of this selection: at most one remote action, on settled text. */
    private val automatic = AutomaticTranslation()

    /**
     * A region was selected (or re-selected). [action] is what to do with it right away:
     * [SelectionAction.TEXT] reads it, [SelectionAction.TRANSLATE] reads and translates it,
     * [SelectionAction.SEARCH] reads it and searches the web for the text, [SelectionAction.IMAGE]
     * searches its picture, [SelectionAction.CHAT] gives that to the AI chat and
     * [SelectionAction.NONE] only offers the actions. QR codes are looked for where the text is read. [plan] is the route
     * the caller already resolved: an automatic retry carries its stored plan, a resize its
     * re-derived one. Without one, a fresh translation resolves the current route.
     */
    fun onSelection(r: RectF, action: SelectionAction = Prefs.afterSelection, after: (() -> Unit)? = null,
                    plan: TranslationPlan? = null) = answer(r, action, after, plan, again = false)

    /** [onSelection], with [again] set for the same selection's settled re-answer. */
    private fun answer(r: RectF, action: SelectionAction, after: (() -> Unit)?, plan: TranslationPlan?,
                       again: Boolean) {
        val f = frames.frame ?: return
        val a = areas.current ?: return
        // A new run's automatic translation is due; the same selection's re-answer keeps the one
        // the first answer may already have committed.
        if (!again) automatic.reset()
        // The plan belongs to a translation action: the route it will use after the read.
        val route = if (action == SelectionAction.TRANSLATE) plan ?: activity.actions.currentTranslationPlan() else null
        a.translationPlan = route
        // A result page belongs to the old rectangle/action: drop it before anything else runs.
        if (a.panel.page != null) { a.panel.page = null; if (panel.webKind != null) panel.closeWeb(quiet = true) }
        a.rectF = RectF(r); a.text = null; a.action = action; activity.selText = null
        activity.syncSearchHint()
        // The old card, the Copy action that belongs to it and its text are the previous
        // rectangle's: the new generation starts from an empty panel, whatever the read returns.
        activity.results.removeAllViews()
        val rect = a.rect
        selection.setSelectionActions()
        panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        selection.reveal(RectF(r))
        when (action) {
            SelectionAction.NONE -> { activity.results.removeAllViews(); renderer.note(activity.getString(R.string.ov_choose_selection)); after?.invoke(); return }
            SelectionAction.IMAGE -> { activity.results.removeAllViews(); activity.actions.searchImage(ImageSearchRequest.Region(rect)); after?.invoke(); return }
            SelectionAction.CHAT -> { activity.results.removeAllViews(); activity.chat(); after?.invoke(); return }
            SelectionAction.TEXT, SelectionAction.TRANSLATE, SelectionAction.SEARCH -> Unit
        }
        // A long capture is always read on device, whatever its height (FEATURES.md).
        val long = !OcrUploadPolicy.cloudEligible(frames.kind)
        val cloud = activity.online && CloudOcr.ready && Net.allowed(Feature.OCR) && !long
        reader.noteCloudBlocked(long)
        val wantText = action.reads
        val full = Rect(0, 0, f.width, f.height)
        // Text already read for the whole screen (Text mode, or read in advance) answers at once,
        // and so does the apps' own text where it covers the selection.
        val known = reader.lines
        val knownCounts = reader.counts
        // Base never answers an online read from the on-device pre-read: its `pre` future was
        // dropped when cloud recognition was chosen.
        val preDone = !cloud && reader.preReadDone()
        val appHit = if (wantText && known == null && !preDone) reader.appLines()?.let { reader.inside(it, full, rect) }?.takeIf { it.isNotEmpty() } else null
        val ocr = wantText && (cloud || LocalOcr.ready || appHit != null)
        val t0 = SystemClock.elapsedRealtime(); val sentBytes = java.util.concurrent.atomic.AtomicLong() // this read's own uploads
        val quick = ocr && (known != null || preDone || appHit != null)
        var fromScreen = false
        var readCounts: LocalOcr.Counts? = null
        activity.workCtl.workFuture(if (ocr && !quick) activity.getString(if (cloud) R.string.ov_reading_selection_online else R.string.ov_looking_selection_device) else null, { w ->
            // A tap during the pre-read answers a square, is then refined to the object box and
            // answers again: stop the superseded run instead of letting two OCRs compete for cores.
            if (w.isCancelled) throw CancellationException("selection superseded")
            val tA = SystemClock.elapsedRealtime()
            val img = frames.pixelsFast(rect)
            val tB = SystemClock.elapsedRealtime()
            // A superseded answer must not start a decoder: a scan already running cannot be
            // stopped, so check before it starts.
            if (w.isCancelled) throw CancellationException("selection superseded")
            // Codes are looked for alongside the text, not before it: a thorough scan of a large
            // region alone takes about as long as reading it. Large regions get the quick scan.
            val codesF = CompletableFuture.supplyAsync({
                if (w.isCancelled) return@supplyAsync emptyList<Code>()
                Qr.scan(img, 1f, rect.left.toFloat(), rect.top.toFloat(), thorough = img.width * img.height < 600_000)
            }, App.io)
            w.own(codesF)
            val selectionCounts = LocalOcr.Counts()
            fun answer(screen: List<TextLine>?, screenCounts: LocalOcr.Counts?): Pair<List<Code>, List<TextLine>?> {
                val whole = appHit ?: screen?.let { reader.inside(it, full, rect) }?.takeIf { it.isNotEmpty() }
                fromScreen = whole != null
                readCounts = if (appHit != null) knownCounts else if (whole != null) screenCounts else selectionCounts
                // Not found there (small text the whole-screen pass missed): read the selection
                // itself. The cloud request is exactly the selected rectangle, so no pixel
                // outside it leaves the phone; local inference gets a margin, because text
                // touching the crop edge is often not detected.
                val lines = if (!ocr) null else whole ?: if (!cloud && !LocalOcr.ready) emptyList() else {
                    if (cloud) {
                        // Pixels and the code scan are already running: check once more before
                        // the encode and the upload, which would both be wasted work.
                        if (w.isCancelled) throw CancellationException("selection superseded")
                        val jpeg = frames.jpegOf(f, rect, CloudCrop.MAX_SIDE, 90)
                        if (w.isCancelled) throw CancellationException("selection superseded")
                        reader.inside(Net.countSent(sentBytes) { CloudOcr.run(jpeg, CloudCrop.backScale(rect.width(), rect.height()),
                            cancelled = { w.isCancelled }) }, rect, rect)
                    } else {
                        if (w.isCancelled) throw CancellationException("selection superseded")
                        val m = activity.dp(14)
                        val padded = Rect(maxOf(0, rect.left - m), maxOf(0, rect.top - m), minOf(f.width, rect.right + m), minOf(f.height, rect.bottom + m))
                        // The crop and the native inference are the expensive stages: a run
                        // superseded while waiting for a worker stops before each of them.
                        if (w.isCancelled) throw CancellationException("selection superseded")
                        reader.inside(LocalOcr.run(if (padded == rect) img else frames.pixelsFast(padded), 1280, cancelled = { w.isCancelled }, counts = selectionCounts), padded, rect)
                    }
                }
                if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "selection: pixels ${tB - tA} ms, text ${SystemClock.elapsedRealtime() - tB} ms")
                if (w.isCancelled) throw CancellationException("selection superseded")
                // Text found: show it now and add any codes when their scan ends. Otherwise the codes
                // are the answer (or decide the "nothing found" note): wait for them.
                return if (!lines.isNullOrEmpty()) {
                    codesF.thenAccept { cs -> if (cs.isNotEmpty()) App.ui { if (!w.isCancelled && !activity.isDestroyed) { renderer.showCodes(cs, false); activity.codeChips.add(cs, a) } } }
                    emptyList<Code>() to lines
                } else codesF.get() to lines
            }
            // The pre-read is still running: continue from its completion (or the five-second
            // limit) on the pool instead of holding this worker until it ends.
            if (ocr && !cloud && known == null && appHit == null)
                reader.linesWithin(w) { !w.isCancelled }.thenApply { read -> answer(read?.lines, read?.counts) }
            else CompletableFuture.completedFuture(answer(if (ocr) known else null, knownCounts))
        }, watch = listOf(a)) { res ->
            activity.results.removeAllViews()
            res.onFailure { activity.fail(it) { onSelection(r, action, after) }; return@workFuture }
            val (codes, lines) = res.getOrThrow()
            selection.setSelectionActions()
            val engine = activity.getString(if (cloud && ocr && !fromScreen) R.string.ov_google_cloud_vision else R.string.ov_on_device_result)
            val sent = android.text.format.Formatter.formatShortFileSize(activity, sentBytes.get())
            renderer.answered(activity.getString(
                when {
                    appHit != null -> R.string.ov_selection_status_app_text
                    fromScreen -> R.string.ov_selection_status_screen
                    else -> R.string.ov_selection_status
                }, engine, SystemClock.elapsedRealtime() - t0, sent))
            if (codes.isNotEmpty()) { renderer.showCodes(codes, false); activity.codeChips.add(codes, a) }
            if (!lines.isNullOrEmpty()) {
                activity.selText = LocalOcr.rows(lines).joinToString("\n") { row -> row.joinToString("   ") { it.text } }; a.text = activity.selText
                activity.syncSearchHint()
                selection.setSelectionActions()
                renderer.textCard(activity.selText.orEmpty())
                selection.entityChips(activity.selText.orEmpty())
            } else if (lines == null && wantText && codes.isEmpty()) {
                if (activity.online && !CloudOcr.ready) activity.onlineSetupHint(activity.getString(R.string.ov_online_ocr_hint))
                else activity.downloadPrompt(LocalOcr.missing(), activity.getString(R.string.ov_recognize_text_on_device)) { onSelection(r, action) }
            }
            val lacking = if (lines == null || cloud) emptyList() else readCounts?.missingParts.orEmpty()
            if (lacking.isNotEmpty()) activity.downloadPrompt(lacking, activity.getString(R.string.ov_script_missing)) {
                // What was read in advance was read without it.
                reader.reset(); reader.preRead(); onSelection(r, action)
            }
            else if (lines != null && !cloud && readCounts?.mostlyUnreadable == true) activity.scriptHint()
            else if (codes.isEmpty() && lines.isNullOrEmpty() && lines != null) { activity.reject(); renderer.note(activity.getString(R.string.ov_no_text_or_codes)) }
            // Text read without its script is no good to translate or search: the offer comes first,
            // and the action goes on after the download, or with a tap on it.
            if (lacking.isEmpty() && action.reads && action != SelectionAction.TEXT) {
                val text = activity.selText
                // Early app text is shown now, but the screen read may still replace it: the
                // automatic translation belongs to the settled answer and runs once (the gate).
                val pendingRead = appHit != null && (reader.isReading || reader.preReadDone())
                if (text != null && automatic.take(settled = !pendingRead)) goOn(action, text, route)
            }
            // Answered from the apps' own text: when the screen read ends before one absolute
            // deadline and finds more in the selection (text in a picture), answer again with it;
            // otherwise the early text is final and the automatic translation runs once on it.
            // The deadline is not extended on timeout, so a stuck read cannot defer it for ever,
            // and a read that ends later is ignored: only one outcome is delivered.
            if (appHit != null) {
                val work = activity.gen.current()
                val deadline = SystemClock.elapsedRealtime() + ScreenReader.PRE_READ_WAIT_MS
                reader.linesWithin(work, deadline) { !work.isCancelled }.whenComplete { read, _ ->
                    App.ui {
                        if (work.isCancelled || activity.isDestroyed || areas.current !== a || activity.selRect != rect) return@ui
                        val all = read?.lines
                        if (all != null && reader.inside(all, full, rect).size > appHit.size) {
                            answer(r, action, null, null, again = true)
                        } else if (action.reads && action != SelectionAction.TEXT) {
                            // The early text is final: commit the automatic action on it.
                            val text = activity.selText
                            if (text != null && automatic.take(settled = true)) goOn(action, text, route)
                        }
                    }
                }
            }
            after?.invoke()
        }
    }

    /** What [action] does with the [text] it read. */
    private fun goOn(action: SelectionAction, text: String, route: TranslationPlan?) =
        if (action == SelectionAction.SEARCH) activity.actions.textSearch(text.take(LONGEST_QUERY)) else activity.actions.translateText(text, route?.engine)

    private companion object {
        const val LONGEST_QUERY = 200
    }
}
