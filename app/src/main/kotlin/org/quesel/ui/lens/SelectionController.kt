package org.quesel.ui.lens

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.Shot
import org.quesel.core.net.Feature
import org.quesel.core.net.RetryDecision
import org.quesel.core.net.SelectionRetry
import org.quesel.core.net.TranslationPlan
import org.quesel.core.ocr.TextLine
import org.quesel.net.CloudOcr
import org.quesel.ml.Code
import org.quesel.ml.LocalOcr
import org.quesel.ml.Qr
import org.quesel.ml.SmartSelect
import org.quesel.core.ui.LensLayout
import org.quesel.core.ui.SheetEdge
import org.quesel.ui.SelectionActions
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import org.quesel.ui.LensView
import org.quesel.ui.Opt
import org.quesel.ui.SelectionAreas
import org.quesel.ui.SelectionMenu
import org.quesel.ui.dp
import org.quesel.ui.ScreenTranscription
import org.quesel.ui.textWordsOf
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture

/**
 * The selection state and every transition between modes and areas: add/replace/edit, the area
 * tabs, the reveal slide and the answer for one selection. A new selection or mode ends the old
 * result page through PanelController.endResults before anything else runs.
 */
class SelectionController(private val activity: LensActivity) {
    /** The selection the frozen screen is moved up for, so the panel does not cover it. */
    private var revealed: RectF? = null
    private var revealBelow = 0
    private var adding = false

    private val lens get() = activity.lens
    private val panel get() = activity.panel
    private val areas get() = activity.areas
    private val renderer get() = activity.renderer
    private val reader get() = activity.reader

    /** Back to circling; [stay] keeps the panel where it is (Text left from the panel). */
    fun enterSelect(stay: Boolean = false) {
        panel.endResults(clearPage = true)
        activity.gen.next(); activity.smartGen.next(); activity.busy(false, null)
        activity.menu.dismissTextBar(); lens.modes = OverlayModes(circle = lens.modes.circle); activity.syncReading()
        lens.overlays = emptyList()
        showIdle(stay = stay); panel.syncBar()
    }

    /**
     * Nothing selected: the screen's actions. [keepPanel]: the panel stays open on them (collapsed)
     * instead of going to its resting state, which may hide it behind the floating bar.
     */
    fun showIdle(keepPanel: Boolean = false, stay: Boolean = false) {
        activity.gen.next(); activity.busy(false, null); activity.smartGen.next(); clearSelectionState()
        // A hidden panel is not inflated: its content is shown when ensureSheet() first runs.
        if (!activity.sheetReady && activity.sheet.state != BottomSheetBehavior.STATE_HIDDEN) activity.ensureSheet()
        if (activity.sheetReady) activity.idleContent() else activity.idlePending = true
        if (stay) return
        if (keepPanel) panel.show(BottomSheetBehavior.STATE_COLLAPSED) else panel.idle()
    }

    /** Drops the selected areas and their canvas marks, leaving running reads alone. */
    internal fun clearSelectionState() {
        adding = false; lens.addMode = false
        activity.codeChips.clearAreas(); areas.clear(); syncAreas(); activity.selText = null
        lens.setSelection(null); unreveal()
        activity.selectionMenu.hide()
    }

    /** Reads the screen's words for text selection, leaving the panel as it is. */
    fun loadWords() = reader.withScreenText(partial = true) { lines -> lens.words = textWordsOf(lines) }

    fun enterText() {
        panel.endResults(clearPage = true)
        activity.gen.next(); activity.busy(false, null); adding = false; lens.addMode = false
        activity.codeChips.clearAreas(); areas.clear(); syncAreas()
        lens.modes = lens.modes.copy(text = true); panel.syncBar(); activity.syncReading()
        lens.setSelection(null); unreveal(); activity.selectionMenu.hide()
        reader.withScreenText(partial = true) { lines ->
            lens.words = textWordsOf(lines)
            renderer.setOptions( // the checked Text chip leaves Text mode without going back to the bar
                Opt.Toggle(activity.getString(R.string.ov_text), R.drawable.ic_text, selected = true) { activity.leaveTextInPanel() },
                Opt.Action(activity.getString(R.string.ov_select_all), R.drawable.ic_select_all) { lens.selectAllText() })
            if (lines.isEmpty()) { activity.reject(); renderer.note(activity.getString(R.string.ov_no_text_found)); panel.raise() }
            else renderer.note(activity.getString(R.string.ov_tap_drag_words))
        }
    }

    /**
     * The selection's already-read text in the transcription view, with its Copy and Share
     * buttons: the Read text chip uses this instead of reading the same region again.
     */
    fun showTranscription(text: String) {
        panel.endResults(clearPage = true)
        activity.results.removeAllViews()
        renderer.section(activity.getString(R.string.ov_transcription))
        renderer.textCard(text, share = true)
        panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
    }

    /** Every text on screen in one card, in reading order: the bar's Transcribe and the screen button. */
    fun transcribeScreen() {
        panel.endResults(clearPage = true)
        reader.withScreenText { lines ->
            // The captured status bar (clock, carrier) is not part of the app's text.
            val text = ScreenTranscription.text(lines.filter { it.quad.bounds()[1] >= activity.statusBarH })
            if (text.isBlank()) { activity.reject(); renderer.note(activity.getString(R.string.ov_no_text_found)); panel.raise(); return@withScreenText }
            activity.results.removeAllViews(); renderer.section(activity.getString(R.string.ov_transcription))
            renderer.textCard(text, share = true)
            panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        }
    }

    /** A new gesture selection: by default it replaces every area; "Add another area" appends one. */
    fun newSelection(r: RectF, after: (() -> Unit)? = null, add: Boolean = adding) {
        adding = false; lens.addMode = false
        if (add && !areas.canAdd) return
        if (!add) panel.endResults(clearPage = true)
        val wasBusy = activity.busyNow
        // Changing the selection cancels any read, upload or answer still in flight for the old set.
        activity.gen.next(); activity.busy(false, null)
        if (add) {
            val old = areas.current
            if (wasBusy) markInterrupted(old)
            old?.panel?.stash(activity.results)
            if (panel.webKind != null) panel.closeWeb(quiet = true)
        }
        if (add) areas.add(r, Prefs.afterSelection)
        else {
            // The chips are canvas children, not part of the Area objects: remove the old ones
            // before replace() drops those objects.
            activity.codeChips.clearAreas()
            areas.replace(r, Prefs.afterSelection)
        }
        syncAreas(); onSelection(r, after = after)
    }

    fun editSelection(r: RectF) {
        val a = areas.current ?: return
        // A changed region cancels old reads and answers; its codes and chips go with the old shape.
        activity.gen.next(); activity.busy(false, null)
        activity.codeChips.drop(a)
        a.rectF = RectF(r)
        syncAreas(); onSelection(r, retryPlan = a.translationPlan)
    }

    /** "Add another area": the next circle, scribble or tap makes a new area, up to the cap. */
    private fun startAdd() {
        if (!areas.canAdd) return; adding = true; lens.addMode = true
        activity.notify(activity.getString(R.string.ov_add_area_hint))
        unreveal(); panel.idle()
    }

    /** One tab per area (with a close icon) once there are several. */
    internal fun syncAreas() {
        lens.areas = areas.areas.map { RectF(it.rectF) }; lens.active = areas.active.coerceAtLeast(0)
        if (activity.sheetReady) activity.areaBar.visibility = if (areas.size > 1) View.VISIBLE else View.GONE
        if (activity.sheetReady && areas.size > 1) activity.areaTabs.render(areas, { switchArea(it) }, { removeArea(it) }, { showIdle() })
        activity.codeChips.sync()
    }

    /**
     * Marks an area whose running action was cancelled by a switch. A local read may run again
     * by itself; an online action only runs again when the user taps "Run again".
     */
    private fun markInterrupted(a: SelectionAreas.Area?) {
        a ?: return
        a.state = if (retryDecision(a) == RetryDecision.AUTOMATIC) SelectionAreas.AreaState.NEEDS_RERUN else SelectionAreas.AreaState.INTERRUPTED
    }

    /** Whether [a] may repeat its action by itself now; its stored plan and the current route decide. */
    private fun retryDecision(a: SelectionAreas.Area): RetryDecision = SelectionRetry.afterInterruption(a.action, a.translationPlan,
        activity.actions.currentTranslationPlan(), activity.online && CloudOcr.ready && Net.allowed(Feature.OCR))

    /** Switches the panel and the screen outline to another area, saving the one being left. */
    private fun switchArea(i: Int) {
        val to = areas.areas.getOrNull(i) ?: return
        if (i == areas.active) return
        adding = false; lens.addMode = false
        val from = areas.current
        val wasBusy = activity.busyNow
        if (panel.webKind != null) panel.closeWeb(quiet = true)
        if (wasBusy) markInterrupted(from)
        // A pending smart selection belongs to the area it started in, even if the next one has
        // exactly the same bounds.
        activity.gen.next(); activity.smartGen.next(); activity.busy(false, null)
        from?.panel?.stash(activity.results)
        areas.active = i; activity.selText = to.text
        lens.setSelection(RectF(to.rectF)); syncAreas(); reveal(to.rectF)
        setSelectionActions(); panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        // The stored plan decides again now: a provider or source change while away turns the
        // automatic retry back into the user's "Run again".
        val retry = to.state == SelectionAreas.AreaState.NEEDS_RERUN && retryDecision(to) == RetryDecision.AUTOMATIC
        if (retry) { to.state = SelectionAreas.AreaState.FRESH; onSelection(RectF(to.rectF), to.action, retryPlan = to.translationPlan) }
        else { if (to.state == SelectionAreas.AreaState.NEEDS_RERUN) to.state = SelectionAreas.AreaState.INTERRUPTED; showResults(to) }
    }

    /** Removes one area from its tab's close icon; removing the last one clears the selection. */
    private fun removeArea(i: Int) {
        adding = false; lens.addMode = false
        val gone = areas.areas.getOrNull(i) ?: return
        val wasActive = i == areas.active
        // Only work that uses the removed area (its own, or an upload of all areas) is cancelled;
        // another area's running read or upload is left alone.
        val affected = wasActive || (activity.busyNow && gone in activity.busyAreas)
        if (affected) { activity.gen.next(); activity.busy(false, null) }
        if (wasActive) activity.smartGen.next()
        if (wasActive && panel.webKind != null) panel.closeWeb(quiet = true)
        areas.remove(i)
        activity.codeChips.drop(gone)
        if (areas.size == 0) { showIdle(); return }
        syncAreas()
        if (!wasActive) {
            if (affected) {
                // The active area's all-areas page was stopped; its own views are still in the
                // panel, so just drop the page and say why nothing arrives.
                if (panel.webKind != null) panel.closeWeb()
                activity.results.removeAllViews()
                renderer.note(activity.getString(R.string.ov_all_areas_interrupted))
            }
            setSelectionActions(); return
        }
        val a = areas.current ?: return
        activity.selText = a.text
        lens.setSelection(RectF(a.rectF)); setSelectionActions(); reveal(a.rectF); showResults(a)
    }

    /** Restores the area's panel views, its result page and any interrupted-action notice. */
    private fun showResults(a: SelectionAreas.Area) {
        activity.selText = a.text; activity.quietAdds = true; val empty = a.panel.restore(activity.results); activity.quietAdds = false
        if (empty) renderer.note(activity.getString(R.string.ov_choose_area, areas.active + 1))
        if (a.state == SelectionAreas.AreaState.INTERRUPTED) {
            a.state = SelectionAreas.AreaState.FRESH
            val text = when (a.action) {
                SelectionAction.IMAGE -> R.string.ov_interrupted_image_search
                SelectionAction.TRANSLATE -> R.string.ov_interrupted_translation
                else -> R.string.ov_interrupted_text_read
            }
            renderer.card(activity.getString(text), activity.getString(R.string.ov_run_again)) {
                if (areas.current === a) onSelection(a.rectF, a.action)
            }
        }
        a.panel.page?.let { p ->
            // A custom endpoint has no page: show its provider row above the restored answer card.
            if (p.kind == ResultKind.CHAT && p.url.isEmpty()) panel.chatPanel(p.current, p.providers, p.pick)
            else { panel.showWeb(p.kind, p.providers, p.current, p.pick); panel.loadWeb(p.url) }
        }
    }

    /**
     * Slides the frozen screen up so the selection stays visible above the opening panel; [below]
     * is room in view pixels for what hangs under it (text selection handles).
     */
    internal fun reveal(r: RectF, below: Int = 0) { revealed = r; revealBelow = below; follow(panelTarget(), animate = true) }

    internal fun unreveal() { revealed = null; revealBelow = 0; follow(0, animate = true) }

    /**
     * Keeps the selection above a panel whose top edge is at [sheetTop] (0: as now). Follows the
     * panel as it moves, so pulling it down also brings the screen back down; the frozen screen
     * never moves further than the panel covers, or the live screen would show below it.
     */
    fun follow(sheetTop: Int = 0, animate: Boolean = false) {
        val host = activity.findViewById<View>(R.id.canvas_host)
        val h = host.height.toFloat(); if (h <= 0f) return
        val sheet = activity.sheet
        val sheetView = activity.sheetView
        val top = (if (sheetTop > 0) sheetTop.toFloat() else sheetView.top + sheetView.translationY)
            .let { if (sheet.state == BottomSheetBehavior.STATE_HIDDEN && sheetTop == 0) h else it }
        val r = revealed?.let { lens.mapToView(it) }
        val shift = if (r == null) 0f else (r.bottom + revealBelow - (top - activity.dp(16))).coerceIn(0f, maxOf(0f, minOf(r.top - activity.dp(72), h - top - activity.dp(28))))
        host.animate().cancel()
        if (animate) host.animate().translationY(-shift).setDuration(activity.motionDuration(MOTION_MEDIUM2, 300)).setInterpolator(activity.emphasizedEasing())
            .withEndAction { activity.selectionMenu.reposition(); activity.codeChips.reposition(); activity.moveTextBar() }.start()
        else { host.translationY = -shift; activity.selectionMenu.reposition(); activity.codeChips.reposition(); activity.moveTextBar() }
    }

    fun hasReveal(): Boolean = revealed != null

    /** Where the panel's top edge will be once it settles (0 if unknown). */
    private fun panelTarget(): Int {
        val sheet = activity.sheet
        val ph = (activity.sheetView.parent as View).height
        val edge = when (sheet.state) {
            BottomSheetBehavior.STATE_HALF_EXPANDED -> SheetEdge.HALF
            BottomSheetBehavior.STATE_EXPANDED -> SheetEdge.EXPANDED
            BottomSheetBehavior.STATE_COLLAPSED -> SheetEdge.COLLAPSED
            BottomSheetBehavior.STATE_HIDDEN -> SheetEdge.HIDDEN
            else -> return 0
        }
        return LensLayout.panelTop(edge, ph, sheet.halfExpandedRatio, sheet.expandedOffset, sheet.peekHeight)
    }

    /** The answer path lives next door; it owns the selection's read and the smart-selection tap. */
    internal lateinit var answers: SelectionAnswer

    fun onSelection(r: RectF, action: SelectionAction = Prefs.afterSelection, after: (() -> Unit)? = null, retryPlan: TranslationPlan? = null) =
        answers.onSelection(r, action, after, retryPlan)

    internal fun takeAddMode(): Boolean { val v = adding; adding = false; return v }

    internal fun setSelectionActions() {
        val many = areas.size > 1
        val t = activity.selText
        val list = ArrayList<Triple<String, Int, () -> Unit>>()
        for (action in SelectionActions.actions()) when (action) {
            SelectionActions.Action.IMAGE -> list += Triple(activity.getString(if (many) R.string.ov_search_all_areas else R.string.ov_search_image), R.drawable.ic_image_search) {
                if (many) activity.actions.searchImage(null, all = true) else activity.actions.searchImage(activity.selRect)
            }
            SelectionActions.Action.CHAT -> list += Triple(activity.getString(if (many) R.string.ov_chat_all_areas else R.string.ov_ai_chat), R.drawable.ic_chat) { activity.chatActions.chat() }
            SelectionActions.Action.READ -> list += Triple(activity.getString(R.string.ov_read_text), R.drawable.ic_ocr) {
                val text = activity.selText
                if (text != null) showTranscription(text) else activity.selRectF?.let { onSelection(it, SelectionAction.TEXT) }
            }
            SelectionActions.Action.TRANSLATE -> list += Triple(activity.getString(R.string.ov_translate), R.drawable.ic_translate) {
                if (t != null) activity.actions.translateText(t) else activity.selRectF?.let { onSelection(it, SelectionAction.TRANSLATE) }
            }
            SelectionActions.Action.SEARCH_TEXT -> if (t != null) list += Triple(activity.getString(R.string.ov_search_text), R.drawable.ic_search) { activity.actions.textSearch(t) }
            SelectionActions.Action.SAVE -> list += Triple(activity.getString(R.string.ov_save), R.drawable.ic_save) { activity.saveImage(activity.selRect) }
            SelectionActions.Action.SHARE -> list += Triple(activity.getString(R.string.ov_share), R.drawable.ic_share) { activity.shareImage(activity.selRect) }
        }
        renderer.setActions(*list.toTypedArray())
        val region = activity.selRectF ?: return
        activity.selectionMenu.show(
            lens.mapToView(region),
            listOf(
                SelectionMenu.Item(activity.getString(R.string.ov_pin), R.drawable.ic_pin) { pinSelection(region) },
                SelectionMenu.Item(activity.getString(R.string.ov_select_more), R.drawable.ic_layers, enabled = areas.canAdd) { startAdd() },
            ),
        )
    }

    /** Keeps a small copy of the cropped selection above other apps through the accessibility service. */
    private fun pinSelection(region: RectF) {
        tools.pin(region)
    }

    fun scanScreenCodes() { tools.scanCodes() }

    fun selectionThumbRect(): Rect? = tools.thumbRect()

    private val tools by lazy { SelectionTools(activity) }

    /** Entity chips for [src]; the area owns its group so a restore does not bring another's along. */
    fun entityChips(src: String) {
        val a = areas.current ?: return
        val group = a.panel.entityGroup ?: com.google.android.material.chip.ChipGroup(activity).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = activity.dp(8) }
        }.also { a.panel.entityGroup = it }
        (group.parent as? android.view.ViewGroup)?.removeView(group)
        renderEntityChips(group, org.quesel.ui.EntityFinder.find(src))
        if (group.childCount > 0) activity.results.addView(group)
        val g = activity.gen.current()
        org.quesel.ui.EntityFinder.findAsync(src) { list ->
            if (activity.isDestroyed || g.isCancelled || lens.mode != LensMode.SELECT || activity.selText != src ||
                areas.current !== a) return@findAsync
            renderEntityChips(group, list)
            if (group.parent == null && group.childCount > 0) activity.results.addView(group)
        }
    }

    private fun renderEntityChips(group: com.google.android.material.chip.ChipGroup, list: List<org.quesel.ui.EntityFinder.Action>) {
        group.removeAllViews()
        for (a in list) group.addView(com.google.android.material.chip.Chip(activity, null, com.google.android.material.R.attr.chipStyle).apply {
            text = a.label; setChipIconResource(R.drawable.ic_open); isChipIconVisible = true
            setOnClickListener { activity.share.entityAction(a) }
        })
        if (group.childCount == 0 && group.parent != null) (group.parent as? android.view.ViewGroup)?.removeView(group)
    }

    /** Restores what the selection showed once a result page closes. */
    fun afterWebClosed(settled: Int?) {
        activity.results.removeAllViews()
        activity.selText?.let { renderer.section(activity.getString(R.string.ov_text)); renderer.textCard(it); entityChips(it) }
            ?: renderer.note(activity.getString(R.string.ov_choose_selection))
        if (settled == null) panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
    }

    /** Removes the pending smart-selection timeouts at teardown. */
    fun release() { if (::answers.isInitialized) answers.release() }

    private companion object {
        val MOTION_MEDIUM2 = com.google.android.material.R.attr.motionDurationMedium2
    }
}
