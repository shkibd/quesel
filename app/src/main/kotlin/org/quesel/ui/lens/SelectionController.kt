package org.quesel.ui.lens

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.TranslationPlan
import org.quesel.core.vision.ObjectOutline
import org.quesel.core.ui.LensLayout
import org.quesel.core.ui.SheetEdge
import org.quesel.ui.SelectionActions
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration
import org.quesel.ui.LensActivity
import org.quesel.ui.Opt
import org.quesel.ui.SelectionAreas
import org.quesel.ui.SelectionMenu
import org.quesel.ui.dp
import org.quesel.ui.ScreenTranscription
import org.quesel.ui.textWordsOf

/**
 * The selection state and every transition between modes and areas: add/replace/edit, the area
 * tabs, the reveal slide and the answer for one selection. A new selection or mode ends the old
 * result page through PanelController.endResults before anything else runs.
 */
class SelectionController(internal val activity: LensActivity) {
    /** The selection the frozen screen is moved up for, so the panel does not cover it. */
    private var revealed: RectF? = null
    private var revealBelow = 0
    private var adding = false
    /** The panel was already open when the first area was selected: it stays when the last one goes. */
    private var openBefore = false
    // The canvas reads these copies on the UI thread, independently of edits to the selection.
    private val viewAreas = ArrayList<RectF>(SelectionAreas.MAX)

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
        activity.objects.mark()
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

    /** Setting "Words ready to tap": what was read in advance can be selected in Select, without highlights. */
    fun offerWords() {
        if (!Prefs.textReady) return
        lens.readyWords = true
        reader.inAdvance { lines ->
            val words = textWordsOf(lines)
            // Text mode's own read, once there is one, is the better or newer answer.
            App.ui { if (!activity.isDestroyed && reader.lines == null) lens.words = words }
        }
    }

    /** Words were taken in Select: they replace the selected area and what the panel shows for it. */
    fun wordsTaken() {
        if (lens.selection == null && panel.webKind == null) return
        panel.endResults(clearPage = true)
        showIdle()
    }

    /** No word is selected any more; in Select nothing at all is. */
    fun textCleared() {
        unreveal()
        if (lens.modes.text || lens.modes.translate || areas.current != null) return
        activity.selText = null; activity.syncSearchHint()
    }

    fun enterText() {
        panel.endResults(clearPage = true)
        activity.gen.next(); activity.busy(false, null); adding = false; lens.addMode = false
        activity.codeChips.clearAreas(); areas.clear(); syncAreas()
        lens.modes = lens.modes.copy(text = true); panel.syncBar(); activity.syncReading()
        lens.setSelection(null); unreveal(); activity.selectionMenu.hide()
        if (activity.sheetReady) activity.results.removeAllViews()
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
            activity.results.removeAllViews()
            renderer.textCard(text, share = true)
            panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        }
    }

    /**
     * A new gesture selection: by default it replaces every area; "Add another area" appends one.
     * [found] is the object [r] was drawn around, when a tap found one.
     */
    fun newSelection(r: RectF, after: (() -> Unit)? = null, add: Boolean = adding, found: ObjectOutline? = null) {
        adding = false; lens.addMode = false
        if (add && !areas.canAdd) return
        if (areas.size == 0) openBefore = panelOpen()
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
        areas.current?.found = found
        syncAreas(); onSelection(r, after = after)
        if (add && activity.sheetReady) areaReveal.show(areas.current)
    }

    private val areaReveal by lazy { AreaReveal(activity) }

    fun editSelection(r: RectF, found: ObjectOutline? = null) {
        val a = areas.current ?: return
        // A changed region cancels old reads and answers; its codes and chips go with the old shape.
        activity.gen.next(); activity.busy(false, null)
        activity.codeChips.drop(a)
        a.rectF = RectF(r)
        a.found = found
        // A resize is a new selection: it resolves the route as it is now, never the area's stored
        // plan, so an On device switch made while another area was active cannot bring DeepL back.
        syncAreas(); onSelection(r)
    }

    /** "Add another area": the next circle, scribble or tap makes a new area, up to the cap. */
    private fun startAdd() {
        if (!areas.canAdd) return; adding = true; lens.addMode = true
        activity.notify(activity.getString(R.string.ov_add_area_hint))
        unreveal(); panel.idle()
    }

    /** One tab per area (with a close icon) once there are several. */
    internal fun syncAreas() {
        while (viewAreas.size > areas.size) viewAreas.removeAt(viewAreas.lastIndex)
        for (i in areas.areas.indices) {
            val rect = areas.areas[i].rectF
            if (i == viewAreas.size) viewAreas.add(RectF(rect)) else viewAreas[i].set(rect)
        }
        lens.areas = viewAreas
        lens.shapes = areas.areas.map { a -> a.found?.let { AreaShape(it, a.alone) } }
        lens.active = areas.active.coerceAtLeast(0)
        if (activity.sheetReady) activity.areaBar.visibility = if (areas.size > 1) View.VISIBLE else View.GONE
        if (activity.sheetReady && areas.size > 1) activity.areaTabs.render(areas, { toggleArea(it) }, { removeArea(it) }, { showIdle() })
        activity.codeChips.sync()
        activity.syncSearchHint()
        syncAreaSections()
    }

    /** Ends add-another-area mode; a tap inside another area or its removal takes over the shown selection. */
    internal fun stopAdding() { adding = false; lens.addMode = false }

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

    /** The answer path lives next door; it owns the selection's read. */
    internal lateinit var answers: SelectionAnswer

    fun onSelection(r: RectF, action: SelectionAction = Prefs.afterSelection, after: (() -> Unit)? = null, plan: TranslationPlan? = null) {
        WebWarm.start()
        answers.onSelection(r, action, after, plan)
    }

    private fun panelOpen() = (panel.state is PanelState.Sheet || panel.showingResults) &&
        activity.sheet.state != BottomSheetBehavior.STATE_COLLAPSED

    /** The last area was closed: back to the screen's actions, in the panel when it was open before. */
    internal fun deselected() = showIdle(stay = openBefore && panelOpen())

    internal fun takeAddMode(): Boolean { val v = adding; adding = false; return v }

    internal fun setSelectionActions() {
        val t = activity.selText
        val list = ArrayList<Triple<String, Int, () -> Unit>>()
        for (action in SelectionActions.actions()) when (action) {
            SelectionActions.Action.IMAGE -> list += Triple(activity.getString(R.string.ov_search_image), R.drawable.ic_image_search) { searchImage() }
            SelectionActions.Action.CHAT -> list += Triple(activity.getString(R.string.ov_ai_chat), R.drawable.ic_chat) { activity.chatActions.chat() }
            SelectionActions.Action.READ -> list += Triple(activity.getString(R.string.ov_read_text), R.drawable.ic_ocr) {
                val text = activity.selText
                if (text != null) showTranscription(text) else activity.selRectF?.let { onSelection(it, SelectionAction.TEXT) }
            }
            SelectionActions.Action.TRANSLATE -> list += Triple(activity.getString(R.string.ov_translate), R.drawable.ic_translate) {
                if (t != null) activity.actions.translateText(t) else activity.selRectF?.let { onSelection(it, SelectionAction.TRANSLATE) }
            }
            SelectionActions.Action.SEARCH_TEXT -> if (t != null) list += Triple(activity.getString(R.string.ov_search_text), R.drawable.ic_search) { activity.actions.textSearch(t) }
        }
        renderer.setActions(*list.toTypedArray())
        showToolbar()
    }

    private fun searchImage() {
        if (areas.size > 1) activity.actions.searchImage(ImageSearchRequest.EnabledAreas)
        else activity.selRect?.let { activity.actions.searchImage(ImageSearchRequest.Region(it)) }
    }

    private fun showToolbar() {
        val a = areas.current ?: return
        val items = arrayListOf(
            SelectionMenu.Item(activity.getString(R.string.ov_pin), R.drawable.ic_pin) { pinSelection(a.rectF) },
            SelectionMenu.Item(activity.getString(R.string.ov_select_more), R.drawable.ic_layers, enabled = areas.canAdd) { startAdd() },
        )
        // Only an object with a known edge can be told from its background.
        if (a.found != null) items += if (a.alone) SelectionMenu.Item(activity.getString(R.string.ov_whole_area), R.drawable.ic_select_all) { setAlone(a, false) }
            else SelectionMenu.Item(activity.getString(R.string.ov_object_only), R.drawable.ic_lasso_select) { setAlone(a, true) }
        activity.selectionMenu.show(lens.mapToView(a.rectF), items) { areas.areas.indexOf(a).takeIf { it >= 0 }?.let(::removeArea) }
    }

    /** With or without the background: changes what an image search sends, and repeats the one being shown. */
    private fun setAlone(a: SelectionAreas.Area, alone: Boolean) {
        if (areas.current !== a) return
        a.alone = alone
        syncAreas(); showToolbar()
        if (panel.webKind != ResultKind.IMAGE) return
        val page = a.panel.page?.takeIf { it.kind == ResultKind.IMAGE }
        if (page != null) page.pick(page.current) else searchImage()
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
        activity.selText?.let { renderer.textCard(it); entityChips(it) }
            ?: renderer.note(activity.getString(R.string.ov_choose_selection))
        if (settled == null) panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
    }

    /** Removes the pending smart-selection timeouts at teardown. */
    fun release() { activity.smartGen.next() }

    private companion object {
        val MOTION_MEDIUM2 = com.google.android.material.R.attr.motionDurationMedium2
    }
}
