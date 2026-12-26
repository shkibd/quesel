package org.quesel.ui.lens

import android.graphics.RectF
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.EdgeService
import org.quesel.net.BlockedException
import org.quesel.ml.NeedsModelException
import org.quesel.core.ui.LensLayout
import org.quesel.core.ui.SheetEdge
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import org.quesel.ui.LensView
import org.quesel.ui.Opt
import org.quesel.ui.dp
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration
import org.quesel.ui.motionEasing
import org.quesel.ui.releaseWeb
import java.util.Locale
/**
 * The bottom panel and the floating bar: their states, the bar-to-sheet morph, the result page
 * in the WebView and the provider row above it. A result page is closed by one transition
 * ([endResults]) so a mode switch or a new selection cannot leave an old page on screen.
 */
class PanelController(
    private val activity: LensActivity,
    private val sheetView: MaterialCardView,
    private val sheet: BottomSheetBehavior<View>,
    private val lens: LensView,
    private val floatBar: ViewGroup,
    private val ensureSheet: () -> Unit,
    private val results: () -> LinearLayout,
    private val showIdle: (keepPanel: Boolean) -> Unit,
    private val isClosing: () -> Boolean,
) {
    var web: android.webkit.WebView? = null
        private set
    val webKind: ResultKind? get() = (state as? PanelState.Results)?.kind
    /** The panel currently shows a result page; the rest of the code reads this state. */
    val showingResults: Boolean get() = state is PanelState.Results
    /** The provider row's current layout, so a fallback that answered can be marked. */
    private var providerRow: ((String) -> Unit)? = null
    /** The one consent-page retry, bound to its provider and selection. */
    internal val consent = ConsentGate()
    internal val native = NativeResults(activity, this)
    /** The hand-over to an AI chat page shown in the panel, until it has sent or given up. */
    var chatFill: org.quesel.ui.ChatSites.Fill? = null
        private set
    // Volatile: the result page's request checks read [webKind] from WebView threads.
    @Volatile var state: PanelState = PanelState.Hidden
        private set

    /**
     * Paints the panel. BottomSheetBehavior replaces the card's background with its own shape
     * drawable on first layout, tinted with a colour it resolves itself; on some Android 12 builds
     * that tint is nearly transparent and the frozen screen showed through the panel. Both the
     * card and that drawable get [color].
     */
    fun paintSheet(color: Int = MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerLow)) {
        sheetView.setCardBackgroundColor(color)
        (sheetView.background as? com.google.android.material.shape.MaterialShapeDrawable)?.let {
            it.setTintList(null)
            it.fillColor = android.content.res.ColorStateList.valueOf(color)
        }
    }

    fun show(state: Int) {
        if (state != BottomSheetBehavior.STATE_HIDDEN) ensureSheet()
        paintSheet()
        if (state != BottomSheetBehavior.STATE_HIDDEN && morphOpen(state)) return
        if (state != BottomSheetBehavior.STATE_HIDDEN) bar(false)
        if (state == BottomSheetBehavior.STATE_HIDDEN && !sheet.isHideable) return
        sheet.state = state
        // A result page owns the state: opening the sheet under it must not turn it into a plain sheet.
        if (webKind == null) this.state = if (state == BottomSheetBehavior.STATE_HIDDEN) PanelState.Hidden else PanelState.Sheet(state)
    }

    /** While the bar grows into the panel: the panel's settled top, where it is held (-1: not morphing). */
    private var morphTop = -1

    /**
     * Floating bar to panel: the panel is placed where it will settle, clipped to the outline of the
     * bar's row (pill and island, not the arrow), which grows into the panel's shape while the bar's
     * content fades out and the panel's fades in. Returns false (nothing done) when the bar is not showing.
     */
    private fun morphOpen(targetState: Int): Boolean {
        if (!Prefs.animations || sheet.state != BottomSheetBehavior.STATE_HIDDEN || floatBar.visibility != View.VISIBLE || hiding) return false
        val ph = (sheetView.parent as View).height
        // The panel's settled top for the requested state (0: morphs only into half/expanded).
        val target = morphTarget(targetState, ph) ?: return false
        val from = RectF()
        val row: ViewGroup = floatBar.findViewById(R.id.float_row); for (i in 0 until row.childCount) row.getChildAt(i).takeIf { it.visibility == View.VISIBLE }?.let {
            if (from.isEmpty) from.set(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
            else from.union(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
        }
        if (ph <= 0 || from.isEmpty) return false
        from.offset(floatBar.left.toFloat(), floatBar.top + floatBar.translationY - target) // in the settled panel's coordinates
        val w = sheetView.width.toFloat(); val bottom = (ph - target + activity.dp(40)).toFloat() // rounded bottom corners end off screen
        val r0 = from.height() / 2; val r1 = activity.dp(28).toFloat()
        val c0 = MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val c1 = MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerLow)
        val content = activity.sheetContent
        val provider = sheetView.outlineProvider; val clip = sheetView.clipToOutline
        val cur = RectF(from); var rad = r0
        morphTop = target
        sheet.state = targetState
        if (webKind == null) state = PanelState.Sheet(targetState)
        sheetView.translationY = (target - sheetView.top).toFloat()
        content.alpha = 0f
        paintSheet(c0)
        sheetView.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) =
                o.setRoundRect(cur.left.toInt(), cur.top.toInt(), cur.right.toInt(), cur.bottom.toInt(), rad)
        }
        sheetView.clipToOutline = true
        floatBar.animate().cancel(); hiding = true
        floatBar.animate().alpha(0f).setDuration(activity.motionDuration(com.google.android.material.R.attr.motionDurationShort3, 140)).withEndAction {
            if (hiding) { floatBar.visibility = View.GONE; hiding = false; floatBar.alpha = 1f; activity.syncLanguage() }
        }.start()
        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
        morphAnim?.cancel()
        morphAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            // Motion tokens replace these constants in the motion pass; values are the theme's scale.
            duration = activity.motionDuration(com.google.android.material.R.attr.motionDurationLong4, 600); interpolator = activity.emphasizedEasing()
            addUpdateListener {
                val t = it.animatedValue as Float
                cur.set(lerp(from.left, 0f, t), lerp(from.top, 0f, t), lerp(from.right, w, t), lerp(from.bottom, bottom, t))
                rad = lerp(r0, r1, t)
                sheetView.invalidateOutline()
                paintSheet(androidx.core.graphics.ColorUtils.blendARGB(c0, c1, t))
                content.alpha = ((t - 0.25f) / 0.75f).coerceIn(0f, 1f)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    sheetView.outlineProvider = provider; sheetView.clipToOutline = clip
                    paintSheet(c1); content.alpha = 1f
                }
            })
        }.also { it.start() }
        return true
    }
    /** Where [state] settles on a screen of [height] px; null for states the morph does not open into. */
    private fun morphTarget(state: Int, height: Int): Int? = when (state) {
        BottomSheetBehavior.STATE_HALF_EXPANDED -> LensLayout.panelTop(SheetEdge.HALF, height, sheet.halfExpandedRatio, sheet.expandedOffset, sheet.peekHeight)
        BottomSheetBehavior.STATE_EXPANDED -> LensLayout.panelTop(SheetEdge.EXPANDED, height, sheet.halfExpandedRatio, sheet.expandedOffset, sheet.peekHeight)
        else -> null
    }
    /** Called when the sheet settles: a morph's held position and the selection's follow end. */
    fun onSheetSettled(state: Int) {
        if (morphTop >= 0) { morphTop = -1; sheetView.translationY = 0f }
        // Pulling the results down closes them (back to the selection's actions).
        if (state == BottomSheetBehavior.STATE_HIDDEN || state == BottomSheetBehavior.STATE_COLLAPSED) {
            if (showingResults) closeWeb(state)
            if (state == BottomSheetBehavior.STATE_HIDDEN) bar(Prefs.panelAtStart)
        } else fitWeb()
    }
    /** While the sheet slides: hold it at the morph's target or let the selection follow it. */
    fun onSheetSlide(): Float? = if (morphTop >= 0) (morphTop - sheetView.top).toFloat() else null
    /** Makes sure new results are visible: a collapsed or hidden panel opens halfway. */
    fun raise() {
        if (sheet.state == BottomSheetBehavior.STATE_COLLAPSED || sheet.state == BottomSheetBehavior.STATE_HIDDEN) show(BottomSheetBehavior.STATE_HALF_EXPANDED)
    }
    /** The resting state with nothing selected: collapsed panel, floating bar, or nothing. */
    fun idle() {
        if (!sheet.isHideable) { show(BottomSheetBehavior.STATE_COLLAPSED); return }
        sheet.state = BottomSheetBehavior.STATE_HIDDEN
        state = PanelState.Hidden
        bar(Prefs.panelAtStart)
    }
    private var hiding = false
    private var morphAnim: android.animation.ValueAnimator? = null

    fun bar(show: Boolean) {
        val want = show && Prefs.floatingBar && !isClosing()
        val shown = floatBar.visibility == View.VISIBLE && !hiding
        if (want == shown) {
            if (!want && webKind == null) state = if (sheet.state == BottomSheetBehavior.STATE_HIDDEN) PanelState.Hidden else PanelState.Sheet(sheet.state)
            return
        }
        floatBar.animate().cancel()
        if (!Prefs.animations) { floatBar.visibility = if (want) View.VISIBLE else View.GONE; hiding = false; activity.syncLanguage(); return }
        if (want) {
            hiding = false; floatBar.visibility = View.VISIBLE
            floatBar.alpha = 0f; floatBar.translationY = activity.dp(32).toFloat()
            floatBar.animate().alpha(1f).translationY(0f).setDuration(activity.motionDuration(com.google.android.material.R.attr.motionDurationMedium4, 420)).setInterpolator(activity.emphasizedEasing()).start()
            activity.syncLanguage()
        } else {
            hiding = true
            floatBar.animate().alpha(0f).translationY(activity.dp(32).toFloat()).setDuration(activity.motionDuration(com.google.android.material.R.attr.motionDurationShort3, 150)).setInterpolator(activity.motionEasing(com.google.android.material.R.attr.motionEasingEmphasizedAccelerateInterpolator, android.view.animation.AccelerateInterpolator()))
                .withEndAction { if (hiding) { floatBar.visibility = View.GONE; hiding = false; activity.syncLanguage() } }.start()
        }
        if (webKind == null) state = if (want) PanelState.Bar else if (sheet.state == BottomSheetBehavior.STATE_HIDDEN) PanelState.Hidden else PanelState.Sheet(sheet.state)
    }

    /** The bar's Text / Translate toggles; the mode's extra controls unfold beside them. */
    fun syncBar() {
        activity.codeChips.sync()
        val m = lens.modes
        // Paint the top toggle group from the one state model, without re-entering its listener.
        activity.syncingModes = true
        activity.modes.findViewById<MaterialButton>(R.id.mode_text).isChecked = m.text
        activity.modes.findViewById<MaterialButton>(R.id.mode_translate).isChecked = m.translate
        activity.syncingModes = false
        activity.findViewById<MaterialButton>(R.id.float_text).isChecked = m.text
        activity.findViewById<MaterialButton>(R.id.float_translate).isChecked = m.translate
        val circle = activity.findViewById<MaterialButton>(R.id.float_circle); val transcribe = activity.findViewById<MaterialButton>(R.id.float_transcribe)
        val live = activity.findViewById<View>(R.id.float_live)
        circle.isChecked = m.circle
        val wantCircle = m.translate && !m.text; val wantText = m.text
        val wantLive = m.translate && EdgeService.instance != null && !narrow()
        val changed = (circle.visibility == View.VISIBLE) != wantCircle ||
            (transcribe.visibility == View.VISIBLE) != wantText || (live.visibility == View.VISIBLE) != wantLive
        animateBar(changed)
        circle.visibility = if (wantCircle) View.VISIBLE else View.GONE
        transcribe.visibility = if (wantText) View.VISIBLE else View.GONE
        live.visibility = if (wantLive) View.VISIBLE else View.GONE
        activity.syncLanguage()
    }
    /** One threshold for every compact-bar decision: below it the labels do not fit. */
    fun narrow(): Boolean = LensLayout.narrow(activity.resources.configuration.screenWidthDp)

    fun floatBarShowing(): Boolean = Prefs.floatingBar && floatBar.visibility == View.VISIBLE && !hiding

    /** Animates a change of the bar's width or contents, when the bar is there to animate. */
    private fun animateBar(change: Boolean) {
        if (change && Prefs.animations && floatBarShowing() && floatBar.isLaidOut) {
            TransitionManager.beginDelayedTransition(floatBar, AutoTransition().setDuration(activity.motionDuration(com.google.android.material.R.attr.motionDurationShort4, 180)))
        }
    }

    /** In half height the panel runs past the screen bottom: end the page where the screen ends. */
    fun fitWeb() {
        if (!activity.sheetReady) return
        val host = activity.findViewById<View>(R.id.web_host)
        // The app's own list scrolls with the panel, which opens fully before the list moves.
        val off = if (!showingResults || native.showing) 0 else maxOf(0, sheetView.bottom - (sheetView.parent as View).height)
        val lp = host.layoutParams as LinearLayout.LayoutParams
        if (lp.bottomMargin != off) { lp.bottomMargin = off; host.layoutParams = lp }
    }

    private var hostRef: View? = null
    private val hostLoc = IntArray(2)

    /** Over the result page only the header drags the panel; the page itself scrolls. */
    fun updateDraggable(e: android.view.MotionEvent) {
        if (e.actionMasked != android.view.MotionEvent.ACTION_DOWN) return
        val host: View? = hostRef?.takeIf { it.isAttachedToWindow } ?: activity.findViewById<View>(R.id.web_host).also { hostRef = it }
        sheet.isDraggable = host == null || !showingResults || native.showing || !activity.sheetReady || run {
            host.getLocationOnScreen(hostLoc)
            e.rawY < hostLoc[1] || e.rawY >= hostLoc[1] + host.height
        }
    }

    fun updatePeek() {
        if (!activity.sheetReady) return
        val pv = activity.progress
        sheet.peekHeight = pv.top + pv.height + activity.dp(12) + activity.bottomInset
    }

    /** Opens the result panel with a provider switcher; [onPick] runs when another provider is chosen. */
    fun showWeb(kind: ResultKind, providers: List<Pair<String, String>>, current: String, onPick: (String) -> Unit) {
        consent.clear()
        ensureSheet()
        state = PanelState.Results(kind)
        showProviders(providers, current, onPick)
        activity.findViewById<View>(R.id.web_browser).visibility = View.VISIBLE
        activity.findViewById<View>(R.id.scroll).visibility = View.GONE
        activity.findViewById<View>(R.id.actions).parent.let { (it as View).visibility = View.GONE }
        val host = activity.findViewById<ViewGroup>(R.id.web_host)
        host.visibility = View.VISIBLE
        if (web == null) web = org.quesel.ui.Web.create(activity, feature = { webKind?.feature }, onExternal = { activity.open(it.toString()) },
            onLoaded = { url -> chatFill?.onLoaded(url); activity.dataUse.sync() }, onGone = { gone -> if (web === gone) { web = null; cancelChatFill(); consent.clear(); activity.snack(activity.getString(R.string.ov_page_gone)) } },
            pageColor = { if (Prefs.pageTheme) MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerLow) else null },
            onPage = { url -> native.pageStarted(url)
            consent.pageStarted(url, activity.areas.current)?.let { next -> web?.stopLoading(); next() }
        }).also {
            host.addView(it, ViewGroup.LayoutParams(-1, -1))
        }
        web?.stopLoading(); native.await(kind)
        // The user's result-height setting decides the opening height: pull the header for more.
        show(if (Prefs.resultsFull) BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_HALF_EXPANDED)
        fitWeb()
    }

    /** Shows a provider row; the caller decides whether a page or a result card sits under it. */
    fun showProviders(providers: List<Pair<String, String>>, current: String, onPick: (String) -> Unit) {
        consent.provider(current)
        val kind = webKind ?: return
        providerRow = { cur -> activity.findViewById<ViewGroup>(R.id.providers).providerRow(kind, providers.map { (id, name) -> Provider(id, Opt.Toggle(name, null, id == cur) { if (id != cur) onPick(id) }) }) }
        providerRow?.invoke(current)
        activity.findViewById<View>(R.id.web_bar).visibility = View.VISIBLE
    }

    /** Marks [id] as the provider shown (a fallback may have answered instead of the one tapped). */
    fun selectProvider(id: String) { consent.provider(id); providerRow?.invoke(id) }

    fun loadWeb(url: String) {
        if (webKind == null) return
        // Search URLs can come from settings (SearXNG, custom templates): no javascript:, no plain HTTP to the Internet.
        if (!Net.isAllowedPageUrl(url)) { webError(java.io.IOException(activity.getString(R.string.ov_https_only, url))) {}; return }
        web?.let { native.begin(url); org.quesel.ui.Web.load(it, url) { e -> webError(e) { loadWeb(url) } } }
    }

    fun webError(e: Throwable, retry: () -> Unit) {
        if (e is BlockedException || e is NeedsModelException) { closeWeb(); activity.fail(e, retry); return }
        if (e is org.quesel.ui.SiteDataNotClearedException) { activity.notify(e.message ?: activity.getString(R.string.net_clear_failed), activity.getString(R.string.ov_retry)) { retry() }; return }
        // The page follows the panel in every theme: colours come from the theme roles and are
        // formatted into CSS (a literal would break the black and custom-background themes).
        val bg = MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerLow)
        val fg = MaterialColors.getColor(activity.findViewById(R.id.root), com.google.android.material.R.attr.colorOnSurfaceVariant)
        val bgCss = String.format(Locale.US, "#%06X", bg and 0xFFFFFF)
        val fgCss = String.format(Locale.US, "#%06X", fg and 0xFFFFFF)
        native.hide(); web?.setBackgroundColor(bg)
        web?.loadDataWithBaseURL(null, "<html><body style='font:1em sans-serif;padding:16px;background:$bgCss;color:$fgCss'>" +
            android.text.Html.escapeHtml(e.message ?: e.javaClass.simpleName) + "<br><br>" +
            activity.getString(R.string.ov_pick_another_provider) + "</body></html>",
            "text/html", "utf-8", null)
    }

    /** Remembers the page the area shows, so switching back reopens it. */
    fun setPage(kind: ResultKind, providers: List<Pair<String, String>>, current: String, url: String,
                owner: org.quesel.ui.SelectionAreas.Area? = activity.areas.current, pick: (String) -> Unit) {
        owner?.panel?.page = org.quesel.ui.SelectionAreas.Page(kind, providers, current, url, pick)
    }

    private fun blankWeb() { web?.let(org.quesel.ui.Web::blank) }

    /** Closes the result page. [settled]: the panel state the user dragged it to (kept). */
    fun closeWeb(settled: Int? = null, quiet: Boolean = false) {
        if (webKind == null) return
        if (!quiet) activity.areas.current?.panel?.page = null
        consent.clear(); activity.cancelWork(); native.hide()
        state = if (sheet.state == BottomSheetBehavior.STATE_HIDDEN) PanelState.Hidden else PanelState.Sheet(sheet.state)
        chatFill?.cancel(); chatFill = null
        blankWeb()
        activity.findViewById<View>(R.id.web_bar).visibility = View.GONE
        activity.findViewById<View>(R.id.web_host).visibility = View.GONE
        activity.findViewById<View>(R.id.scroll).visibility = View.VISIBLE
        activity.findViewById<View>(R.id.actions).parent.let { (it as View).visibility = View.VISIBLE }
        sheet.isDraggable = true
        fitWeb()
        if (quiet) return
        // A whole-screen search goes back to the screen's actions, in the panel, so another can be
        // picked; a selection's search back to its actions. Only a panel dragged away stays hidden.
        if (activity.selRect == null && !lens.modes.text && !lens.modes.translate) { if (settled != BottomSheetBehavior.STATE_HIDDEN) showIdle(true); return }
        // The upload note replaced what was shown: bring back the selection's text, if any.
        activity.afterWebClosed(settled)
    }

    /**
     * Ends the current result page as part of a mode or selection transition. The caller says
     * whether the page model goes with it: a replaced area already dropped its own.
     */
    fun endResults(clearPage: Boolean) {
        if (clearPage) activity.areas.current?.panel?.page = null
        if (webKind != null) closeWeb(quiet = true)
    }

    /** Puts the provider row above result cards; there is no page under it. */
    fun cardPanel(kind: ResultKind, current: String, providers: List<Pair<String, String>>, pick: (String) -> Unit) {
        ensureSheet(); native.hide()
        state = PanelState.Results(kind)
        setPage(kind, providers, current, "") { pick(it) }
        showProviders(providers, current, pick)
        activity.findViewById<View>(R.id.web_browser).visibility = View.GONE
        activity.findViewById<View>(R.id.web_host).visibility = View.GONE
        activity.findViewById<View>(R.id.scroll).visibility = View.VISIBLE
        activity.findViewById<View>(R.id.actions).parent.let { (it as View).visibility = View.GONE }
        show(if (kind == ResultKind.CHAT || Prefs.resultsFull) BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_HALF_EXPANDED)
        fitWeb()
    }

    /** Stops a web chat page's hand-over script from sending after the user switched away. */
    fun unloadChatPage() {
        chatFill?.cancel(); chatFill = null
        blankWeb()
    }

    fun setChatFill(fill: org.quesel.ui.ChatSites.Fill?) { chatFill = fill }

    fun cancelChatFill() { chatFill?.cancel(); chatFill = null }

    /** Releases the WebView with the overlay; the page model and provider callbacks are dropped. */
    fun release() {
        morphAnim?.cancel(); morphAnim = null
        native.release(); releaseWeb(web); web = null
        hostRef = null; chatFill?.cancel(); chatFill = null; providerRow = null; consent.clear()
    }

}
