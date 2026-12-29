package org.quesel.ui

import android.content.Intent
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import org.quesel.App
import org.quesel.Generation
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Work
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService
import org.quesel.capture.LauncherHold
import org.quesel.capture.Shot
import org.quesel.core.history.HistoryKind
import org.quesel.ml.Code
import org.quesel.ml.Models
import org.quesel.net.Net
import org.quesel.ui.lens.DataUse
import org.quesel.ui.lens.FrameStore
import org.quesel.ui.lens.ChatActions
import org.quesel.ui.lens.ChromeController
import org.quesel.ui.lens.LensActions
import org.quesel.ui.lens.MenuController
import org.quesel.ui.lens.ScreenReader
import org.quesel.ui.lens.ObjectPass
import org.quesel.ui.lens.PanelController
import org.quesel.ui.lens.ResultsRenderer
import org.quesel.ui.lens.SelectionAnswer
import org.quesel.ui.lens.SelectionController
import org.quesel.ui.lens.ShareActions
import org.quesel.ui.lens.SoundSearch
import org.quesel.ui.lens.TapSelection
import org.quesel.ui.lens.WorkController
import org.quesel.ui.lens.bindImageActions

/**
 * The "circle to search" surface. Everything shown here is computed on-device unless the user
 * taps an action that is explicitly online (web/image search, AI, cloud translation).
 */
class LensActivity : AppCompatActivity() {
    internal lateinit var lens: LensView
    internal lateinit var sheet: BottomSheetBehavior<View>
    internal lateinit var selectionMenu: SelectionMenu
    internal lateinit var modes: MaterialButtonToggleGroup
    /** Set while [PanelController.syncBar] paints the top mode buttons, so their listener is not re-entered. */
    internal var syncingModes = false
    // The sheet's ~40 views are inflated on first use: a default open shows only the floating bar.
    internal var sheetReady = false
    internal var idlePending = false
    internal lateinit var sheetContent: LinearLayout
    internal lateinit var areaBar: View
    internal lateinit var areaTabs: AreaTabs
    private lateinit var _results: LinearLayout
    private lateinit var _actions: LinearLayout
    private lateinit var _progress: LinearProgressIndicator
    private lateinit var _query: TextInputEditText
    internal lateinit var aiChat: AiChat
    internal val results get(): LinearLayout { ensureSheet(); return _results }
    internal val actionTiles get(): LinearLayout { ensureSheet(); return _actions }
    internal val progress get(): LinearProgressIndicator { ensureSheet(); return _progress }
    internal val queryField get(): TextInputEditText { ensureSheet(); return _query }
    /** The screenshot and every crop of it; workers lease the frame through it. */
    internal lateinit var frames: FrameStore
    internal val areas = SelectionAreas(); private val area get() = areas.current
    /** History's clear count when this overlay opened: a clear since then drops its entries. */
    internal val historyClears = org.quesel.history.HistoryStore.clearCount()
    internal val selRect: Rect? get() = area?.rect
    internal val selRectF: RectF? get() = area?.rectF
    internal val online get() = Prefs.showSource && Prefs.online
    internal var selText: String? = null
    internal var quietAdds = false
    internal var busyNow = false

    internal lateinit var codeChips: CodeChips
    /** The overlay's cancellation tree: everything started for this overlay hangs off it. */
    internal val workRoot = Work()
    internal val gen = Generation(workRoot)
    /** The areas the running [work] belongs to; removing one of them cancels that work. */
    internal var busyAreas: List<SelectionAreas.Area> = emptyList()
    /** Invalidates object-selection inference when the tap, mode or overlay changes. */
    internal val smartGen = Generation(workRoot)
    /** The app this overlay's screenshot shows (empty when unknown); kept for the history. */
    internal var source = ""
    internal val sourceName get() = source
    internal var bottomInset = 0
    internal var statusBarH = 0
    /** Download listeners this overlay registered, removed when it closes. */
    internal val downloadListeners = ArrayList<Models.Listener>()
    internal lateinit var sheetView: MaterialCardView
    internal lateinit var panel: PanelController
    internal lateinit var renderer: ResultsRenderer
    internal lateinit var menu: MenuController
    internal lateinit var reader: ScreenReader
    internal lateinit var floatBar: ViewGroup
    internal var closing = false
    /** Listed in recents while an edge hold settles (LauncherHold.listTask). */
    internal var listedInRecents = false
    /** Fixed source language for this overlay session; null detects each text (the default). */
    internal var translateSource: String? = null
    /** The engine the last translation ran with, for the language list and re-runs. */
    internal var translateEngine: String? = null
    /** The translation route: a chip pick, dropped by the On device / Online switch. */
    internal val translationRoute = org.quesel.core.net.TranslationRoute()
    internal lateinit var selection: SelectionController
    internal lateinit var answers: SelectionAnswer
    internal lateinit var taps: TapSelection
    internal lateinit var objects: ObjectPass
    internal lateinit var actions: LensActions
    internal lateinit var chatActions: ChatActions
    internal lateinit var share: ShareActions
    internal val dataUse by lazy { DataUse(this) }
    internal val sound by lazy { SoundSearch(this) }
    internal lateinit var chrome: ChromeController
    internal lateinit var workCtl: WorkController
    /** The pending live-translation hand-over runnable; a second start replaces it. */
    internal var liveHandOver: Runnable? = null

    override fun attachBaseContext(newBase: android.content.Context) {
        Theming.prepare() // before the AppCompat delegate reads the day/night mode
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Shot.mark("onCreate")
        setTheme(R.style.Theme_Quesel_Lens)
        Theming.apply(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        currentRef = java.lang.ref.WeakReference(this)
        EdgeService.instance?.suspend(true) // the strip must not fire under the overlay
        EdgeService.instance?.let { EdgeModes.stopAllForCapture(it) } // a mode's overlay must not be in the frozen frame
        val taken = Shot.take()
        val f = taken?.bitmap
        if (f == null || f.isRecycled) {
            if (intent.getBooleanExtra("no_screenshot", false)) Toast.makeText(this,
                getString(R.string.ov_no_screenshot_assistant), Toast.LENGTH_LONG).show()
            finish(); return
        }
        frames = FrameStore(f, taken.kind) { e -> App.ui { if (!isDestroyed) fail(e) {} } }
        source = taken.source
        if (Shot.graceUntil > SystemClock.elapsedRealtime()) LauncherHold.listTask(this, true) // opened on a hold
        setContentView(R.layout.lens)
        lens = LensView(this).also { findViewById<ViewGroup>(R.id.canvas_host).addView(it, ViewGroup.LayoutParams(-1, -1)) }
        lens.frame = f
        selectionMenu = SelectionMenu(this, findViewById(R.id.canvas_host))
        codeChips = CodeChips(this, findViewById(R.id.canvas_host), lens, areas, ::copy,
            { codes, replace -> renderer.showCodes(codes, replace) }, ::openCode)
        renderer = ResultsRenderer(this, { results }, { actionTiles }, ::copy, ::shareText, ::open, ::openCode, { panel.raise() }, dataUse::answered)
        modes = findViewById(R.id.modes)
        sheetView = findViewById<MaterialCardView>(R.id.sheet)
        sheet = BottomSheetBehavior.from(sheetView)
        floatBar = findViewById(R.id.float_bar)
        panel = PanelController(this, sheetView, sheet, lens, floatBar,
            { ensureSheet() }, { results }, { selection.showIdle(keepPanel = it) }, { closing })
        menu = MenuController(this, lens)
        reader = ScreenReader(this, frames)
        selection = SelectionController(this)
        actions = LensActions(this)
        chatActions = ChatActions(this)
        share = ShareActions(this)
        objects = ObjectPass(this)
        taps = TapSelection(this, selection)
        answers = SelectionAnswer(this, selection)
        selection.answers = answers
        chrome = ChromeController(this)
        workCtl = WorkController(this)
        chrome.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("refront", false)) return // brought back in front after the edge hold
        // A new capture while open (assistant gesture): start over with the new frame.
        setIntent(intent); recreate()
    }

    // Listed in recents, the task would stay there as an empty card.
    override fun finish() { if (listedInRecents) finishAndRemoveTask() else super.finish() }

    override fun onResume() { super.onResume(); resumedNow = true }
    override fun onPause() {
        super.onPause()
        resumedNow = false
        // Android 16 may hide an overlay that was covered while it opened without ever stopping it.
        // Later on a pause is a dialog over the overlay, such as the share sheet: that one stays.
        coveredEarly = SystemClock.elapsedRealtime() - Shot.graceUntil < 0
        if (coveredEarly && !isChangingConfigurations) closeIfCovered()
    }

    override fun onStop() {
        super.onStop()
        // Leaving = done; nothing lingers in memory. During the hold and just after it the launcher's
        // own edge gesture may cover the overlay: the edge service brings it back (see
        // EdgeService.release). One still covered when that grace is over closes, or, alive but
        // unseen, it would keep the strips suspended and the shortcut dead (2026-12-10).
        if (!isChangingConfigurations) closeIfCovered()
    }

    private var coveredEarly = false
    private val coveredCheck = Runnable { closeIfCovered() }
    private fun closeIfCovered() {
        if (isFinishing || resumedNow || !coveredEarly && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        // The margin lets a re-front started at the end of the grace arrive.
        if (SystemClock.elapsedRealtime() - Shot.graceUntil > COVERED_MARGIN_MS) finish() // a difference: graceUntil may be Long.MAX_VALUE
        else window.decorView.run { removeCallbacks(coveredCheck); postDelayed(coveredCheck, COVERED_MARGIN_MS) }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Every task, future and main-thread callback this overlay started stops here.
        workRoot.cancel()
        window.decorView.removeCallbacks(coveredCheck)
        if (currentRef?.get() === this) { currentRef = null; EdgeService.instance?.suspend(false); Shot.graceUntil = 0 }
        if (isFinishing) Net.persistCounters()
        if (::lens.isInitialized) lens.frame = null
        if (::reader.isInitialized) reader.release()
        liveHandOver = null // the root cancel above removed it from the handler
        if (::selection.isInitialized) selection.release()
        if (::frames.isInitialized) frames.release()
        if (::panel.isInitialized) { panel.release(); dataUse.release() }
        // Only this overlay's own download prompts: the settings screen may still be listening.
        downloadListeners.forEach { Models.listeners -= it }; downloadListeners.clear()
        EntityFinder.clear()
    }

    internal fun ensureSheet() = chrome.ensureSheet()

    internal fun setResults(results: LinearLayout, actions: LinearLayout, progress: LinearProgressIndicator,
                            query: TextInputEditText) {
        _results = results; _actions = actions; _progress = progress; _query = query
        bindImageActions()
    }

    internal fun openSettings(open: String? = null) = chrome.openSettings(open)
    internal fun dismiss() = chrome.dismiss()
    internal fun intro() = chrome.intro()
    internal fun idleContent() = chrome.idleContent()
    internal fun leaveTextInPanel() = chrome.leaveTextInPanel()

    internal fun syncLanguage() { if (::menu.isInitialized) menu.syncLanguage() }
    internal fun moveTextBar() { if (::menu.isInitialized) menu.moveTextBar() }
    internal fun applyLanguage() = menu.applyLanguage()
    /** Stops whatever is being read, uploaded or answered for the previous state. */
    internal fun cancelWork() { gen.next(); busy(false, null) }

    // ------------------------------------------------------------------ background work
    internal fun <T> work(label: String?, task: (Work) -> T, watch: List<SelectionAreas.Area> = emptyList(),
                          done: (Result<T>) -> Unit) = workCtl.work(label, task, watch, done)

    internal fun <T> workGuarded(label: String?, task: (org.quesel.net.Cancellation) -> T,
                                 watch: List<SelectionAreas.Area> = emptyList(), done: (Result<T>) -> Unit) =
        workCtl.guarded(label, task, watch, done = done)

    internal fun selectionGuard(): () -> Boolean = workCtl.guard()
    internal fun busy(on: Boolean, label: String?) = workCtl.busy(on, label)
    internal fun syncReading() = workCtl.syncReading()

    /** Over the result page only the header drags the panel; the page itself scrolls. */
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN && ::panel.isInitialized) panel.updateDraggable(e)
        return super.dispatchTouchEvent(e)
    }

    // ------------------------------------------------------------------ controller entry points
    internal fun onSelection(r: RectF, action: org.quesel.ui.lens.SelectionAction = Prefs.afterSelection,
                            after: (() -> Unit)? = null) = selection.onSelection(r, action, after)

    internal fun enterTranslate(engine: String? = null) = actions.enterTranslate(engine)
    internal fun translateText(t: String, engine: String? = null) = actions.translateText(t, engine)
    internal fun textSearch(q: String, engine: String = Prefs.textEngine) = actions.textSearch(q, engine)
    internal fun startLiveTranslate() = actions.startLiveTranslate()
    internal fun sourceTranslator() = actions.sourceTranslator()
    internal fun submitQuery() = actions.submitQuery()

    internal fun searchImage(request: org.quesel.ui.lens.ImageSearchRequest, engine: String = Prefs.imageEngine, q: String = "", picked: Boolean = false) =
        actions.searchImage(request, engine, q, picked)

    internal fun chat(id: String? = null, whole: Boolean? = null) = chatActions.chat(id, whole)

    internal fun open(url: String) = share.open(url)
    internal fun openCode(c: Code, intent: Intent) = share.openCode(c, intent)
    internal fun copy(t: String) = share.copy(t)
    internal fun shareText(t: String) = share.shareText(t)
    internal fun shareImage(rect: Rect?) = share.shareImage(rect)
    internal fun saveImage(rect: Rect?) = share.saveImage(rect)
    internal fun fail(e: Throwable, retry: () -> Unit) = share.fail(e, retry)
    internal fun entityAction(a: EntityFinder.Action) = share.entityAction(a)

    internal fun recordHistory(kind: HistoryKind, provider: String, text: String, url: String = "",
                               from: String = "", to: String = "", thumb: Rect? = null) =
        share.record(kind, provider, text, url, from, to, thumb)

    internal fun addResult(v: View) = renderer.add(v)

    /** Feedback in the visible overlay: a Snackbar above the panel or the floating bar. */
    internal fun notify(message: String, action: String? = null, onAction: (() -> Unit)? = null) {
        val anchor = when {
            panel.floatBarShowing() -> floatBar
            // Above the sheet when its top leaves room; an expanded sheet gets the root, drawn
            // over it, because an anchor near the status bar would push the Snackbar off screen.
            sheet.state != BottomSheetBehavior.STATE_HIDDEN && sheetView.visibility == View.VISIBLE &&
                sheetView.top > resources.displayMetrics.heightPixels / 3 -> sheetView
            else -> null
        }
        // Something to tap needs time to be read and reached.
        val duration = if (action == null) snackTime(message) else maxOf(snackTime(message), 6_000)
        Snackbar.make(findViewById(R.id.root), message, duration).apply {
            anchor?.let { setAnchorView(it) }
            if (action != null && onAction != null) setAction(action) { onAction() }
        }.show()
    }

    internal fun toast(s: String) = notify(s)
    internal fun snack(s: String) = notify(s)

    internal fun onlineSetupHint(text: String) = renderer.card(text, getString(R.string.ov_settings)) { openSettings() }

    /** Many boxes looked like text but no enabled script model could read them. */
    internal fun scriptHint() = renderer.card(
        getString(R.string.ov_script_hint, Prefs.ocrScriptSet.joinToString { it.id }),
        getString(R.string.ov_models),
    ) { openSettings("models") }

    internal fun afterWebClosed(settled: Int?) = selection.afterWebClosed(settled)
    internal fun selectionThumbRect(): Rect? = selection.selectionThumbRect()
    internal fun reject() = share.reject()

    companion object {
        /** The open overlay, weakly: a static field must not keep an activity (and its frame) alive. */
        @Volatile private var currentRef: java.lang.ref.WeakReference<LensActivity>? = null
        val current: LensActivity? get() = currentRef?.get()
        @Volatile var resumedNow = false
            private set
        private const val COVERED_MARGIN_MS = 500L
    }
}
