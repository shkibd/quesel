package org.quesel.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.format.Formatter
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.ActionMode
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService
import org.quesel.capture.Pins
import org.quesel.capture.ShareProvider
import org.quesel.capture.Shot
import org.quesel.core.history.HistoryKind
import org.quesel.core.mt.MtLanguages
import org.quesel.core.net.ProviderOrder
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Paragraphs
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine
import org.quesel.core.vision.TapTarget
import org.quesel.history.HistoryStore
import org.quesel.ml.Code
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.ml.NeedsModelException
import org.quesel.ml.Qr
import org.quesel.ml.SmartSelect
import org.quesel.ml.TallOcr
import org.quesel.ml.argb
import org.quesel.net.BlockedException
import org.quesel.net.CloudOcr
import org.quesel.net.ConsentNeeded
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.net.Translation
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * The "circle to search" surface. Everything shown here is computed on-device unless the user
 * taps an action that is explicitly online (web/image search, AI, cloud translation).
 */
class LensActivity : AppCompatActivity() {
    private lateinit var lens: LensView
    private lateinit var sheet: BottomSheetBehavior<View>
    private lateinit var selectionMenu: SelectionMenu
    private lateinit var modes: MaterialButtonToggleGroup
    // The sheet's ~40 views are inflated on first use: a default open shows only the floating bar.
    private var sheetReady = false
    private var idlePending = false
    private lateinit var sheetContent: LinearLayout
    private lateinit var areaBar: View
    private lateinit var areaTabs: AreaTabs
    private lateinit var _results: LinearLayout
    private lateinit var _actions: ChipGroup
    private lateinit var _progress: LinearProgressIndicator
    private lateinit var _query: TextInputEditText
    private lateinit var aiChat: AiChat
    private val results get(): LinearLayout { ensureSheet(); return _results }
    private val actions get(): ChipGroup { ensureSheet(); return _actions }
    private val progress get(): LinearProgressIndicator { ensureSheet(); return _progress }
    private val query get(): TextInputEditText { ensureSheet(); return _query }
    private var frame: Bitmap? = null
    // Background tasks still reading [frame]; it is recycled when the last one ends after destroy.
    private val frameUsers = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var released = false

    /**
     * A software copy of [r] of the frame that the caller owns and may recycle. Never the frame
     * itself: for a rect covering the whole frame, createBitmap returns the frame unchanged.
     */
    private fun cropOf(f: Bitmap, r: Rect): Bitmap {
        val c = Bitmap.createBitmap(f, r.left, r.top, r.width(), r.height())
        val copy = c.copy(Bitmap.Config.ARGB_8888, false)
        if (c !== f && c !== copy) c.recycle()
        return copy
    }

    /** [r] of [f] scaled to fit [maxW]×[maxH] in one step: no full-resolution crop first. */
    private fun scaledCrop(f: Bitmap, r: Rect, maxW: Int, maxH: Int): Bitmap {
        val s = minOf(1f, maxW.toFloat() / r.width(), maxH.toFloat() / r.height())
        val m = android.graphics.Matrix().apply { setScale(s, s) }
        val cut = Bitmap.createBitmap(f, r.left, r.top, r.width(), r.height(), m, true)
        // The whole frame unscaled comes back as the frame itself: callers recycle the result.
        if (cut === f) return f.copy(Bitmap.Config.ARGB_8888, false)
        // From a hardware frame this is a hardware bitmap: copy it to one the encoder can read.
        return if (cut.config == Bitmap.Config.HARDWARE) cut.copy(Bitmap.Config.ARGB_8888, false).also { cut.recycle() } else cut
    }

    private fun scaledCrop(f: Bitmap, r: Rect, maxSide: Int) = scaledCrop(f, r, maxSide, maxSide)

    private fun recycleIfIdle() {
        if (released && frameUsers.get() == 0) synchronized(frameUsers) { frame?.recycle(); frame = null }
    }

    /** Runs [task] on a background thread; the frame stays alive until it returns. */
    private fun bg(task: () -> Unit) {
        frameUsers.incrementAndGet()
        App.bg.execute { try { if (!released) task() } finally { frameUsers.decrementAndGet(); recycleIfIdle() } }
    }

    /** Like [bg], but [always] runs even when the overlay was released before the task started. */
    private fun bg(task: () -> Unit, always: () -> Unit) {
        frameUsers.incrementAndGet()
        App.bg.execute { try { if (!released) task() } finally { always(); frameUsers.decrementAndGet(); recycleIfIdle() } }
    }
    /**
     * Software copy of the frame's pixels, made while a reader needs it. The frame is a hardware
     * bitmap: every read of it is a copy back from graphics memory, slow enough to show (~0.4 s
     * per selection on the emulator), while cutting regions out of this array costs next to
     * nothing. The copy is dropped as soon as no reader and no scheduled open-path reader is
     * left, and rebuilt lazily when a later selection or translation needs it.
     */
    private var pixelCache: ArgbImage? = null
    private var pixelUsers = 0
    /** Pre-read and the automatic QR scan, from scheduling to completion: the copy outlives both. */
    private var eagerPixels = 0
    private val pixelLock = Any()

    private fun <T> withPixels(r: Rect? = null, block: (ArgbImage) -> T): T {
        val full = synchronized(pixelLock) {
            val c = pixelCache ?: (frame ?: throw IllegalStateException("no frame")).argb().also { pixelCache = it }
            pixelUsers++
            c
        }
        try {
            val img = if (r == null || (r.left == 0 && r.top == 0 && r.width() == full.width && r.height() == full.height)) full
                else {
                    val out = IntArray(r.width() * r.height())
                    for (y in 0 until r.height()) System.arraycopy(full.pixels, (r.top + y) * full.width + r.left, out, y * r.width(), r.width())
                    ArgbImage(r.width(), r.height(), out)
                }
            return block(img)
        } finally { synchronized(pixelLock) { pixelUsers--; dropPixelsIfIdle() } }
    }

    /** Runs an open-path task on [bg]; the pixel copy is kept while it may still need it. */
    private fun runEager(task: () -> Unit) {
        synchronized(pixelLock) { eagerPixels++ }
        bg(task) { synchronized(pixelLock) { eagerPixels--; dropPixelsIfIdle() } }
    }

    private fun dropPixelsIfIdle() { if (pixelUsers == 0 && eagerPixels == 0) pixelCache = null }

    private val areas = SelectionAreas(); private val area get() = areas.current
    private val selRect: Rect? get() = area?.rect
    private val selRectF: RectF? get() = area?.rectF
    private val online get() = Prefs.showSource && Prefs.online
    private var selText: String? = null
    private var adding = false

    private lateinit var codeChips: CodeChips
    private var screenLines: List<TextLine>? = null
    private var gen = 0
    /** The areas the running [work] belongs to; removing one of them cancels that work. */
    private var busyAreas: List<SelectionAreas.Area> = emptyList()
    /** Invalidates object-selection inference when the tap, mode or overlay changes. */
    private var smartGen = 0
    /** The app this overlay's screenshot shows (empty when unknown); kept for the history. */
    private var source = ""
    private var bottomInset = 0
    private var statusBarH = 0
    private var web: android.webkit.WebView? = null
    private var afterConsent: (() -> Unit)? = null
    /** Download listeners this overlay registered, removed when it closes. */
    internal val downloadListeners = ArrayList<Models.Listener>()
    private var webKind: String? = null // "image" | "text" | "translate" | "chat" while the result panel is open
    private lateinit var sheetView: MaterialCardView
    private lateinit var floatBar: ViewGroup
    /** Whole-screen text read on device right after opening ("Read the screen in advance"). */
    private var screenRead: java.util.concurrent.CompletableFuture<List<TextLine>>? = null
    /** The text the apps on screen provided at capture time ("Use the apps' own text"). */
    private var appRead: java.util.concurrent.CompletableFuture<org.quesel.capture.ScreenText.Read>? = null
    private var closing = false
    /** Fixed source language for this overlay session; null detects each text (the default). */
    private var translateSource: String? = null
    /** The engine the last translation ran with, for the language list and re-runs. */
    private var translateEngine: String? = null
    /** An engine chosen from the "Translate with" chips; null follows the settings. */
    private var engineOverride: String? = null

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
        current = this
        EdgeService.instance?.suspend(true) // the strip must not fire under the overlay
        EdgeService.instance?.let { EdgeModes.stopAllForCapture(it) } // a mode's overlay must not be in the frozen frame
        val taken = Shot.take()
        val f = taken?.bitmap
        if (f == null || f.isRecycled) {
            if (intent.getBooleanExtra("no_screenshot", false)) Toast.makeText(this,
                "Turn on “Use screenshot” in your device's default digital assistant settings, or enable the Quesel accessibility service.",
                Toast.LENGTH_LONG).show()
            finish(); return
        }
        frame = f; source = taken.source
        setContentView(R.layout.lens)
        lens = LensView(this).also { findViewById<ViewGroup>(R.id.canvas_host).addView(it, ViewGroup.LayoutParams(-1, -1)) }
        lens.frame = f
        selectionMenu = SelectionMenu(this, findViewById(R.id.canvas_host))
        codeChips = CodeChips(this, findViewById(R.id.canvas_host), lens, areas)
        modes = findViewById(R.id.modes)
        sheetView = findViewById<MaterialCardView>(R.id.sheet)
        sheet = BottomSheetBehavior.from(sheetView)
        floatBar = findViewById(R.id.float_bar)
        // The panel can be swiped away (and starts hidden) with the floating bar or when it is not
        // shown at start; otherwise it always keeps at least its collapsed strip.
        sheet.isHideable = Prefs.floatingBar || !Prefs.panelAtStart
        sheet.state = if (sheet.isHideable) BottomSheetBehavior.STATE_HIDDEN else BottomSheetBehavior.STATE_COLLAPSED
        sheet.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(v: View, state: Int) {
                if (morphTop >= 0 && state != BottomSheetBehavior.STATE_SETTLING) { morphTop = -1; v.translationY = 0f }
                if (revealed != null && state != BottomSheetBehavior.STATE_SETTLING && state != BottomSheetBehavior.STATE_DRAGGING) follow()
                when (state) {
                    BottomSheetBehavior.STATE_HIDDEN -> { if (webKind != null) closeWeb(state); bar(Prefs.panelAtStart) }
                    // Pulling the results down closes them (back to the selection's actions).
                    BottomSheetBehavior.STATE_COLLAPSED -> if (webKind != null) closeWeb(state)
                    BottomSheetBehavior.STATE_HALF_EXPANDED, BottomSheetBehavior.STATE_EXPANDED -> fitWeb()
                }
            }
            override fun onSlide(v: View, offset: Float) {
                if (morphTop >= 0) v.translationY = (morphTop - v.top).toFloat() // held in place while the bar grows into it
                else if (revealed != null) follow()
            }
        })
        val top = findViewById<View>(R.id.top)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // Status bar is hidden over the frozen frame; keep the layout where it would be with it shown.
            statusBarH = maxOf(statusBarH, insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top)
            top.updatePadding(top = maxOf(bars.top, statusBarH) + dp(4))
            bottomInset = maxOf(bars.bottom, ime.bottom)
            if (sheetReady) sheetContent.updatePadding(bottom = bottomInset)
            floatBar.updatePadding(bottom = dp(16) + bars.bottom)
            // Fully expanded, the panel stops below the (captured) status bar and camera cutout.
            sheet.expandedOffset = maxOf(bars.top, statusBarH)
            updatePeek()
            insets
        }
        sheetView.post { updatePeek() }
        // The frozen frame already contains the status bar; a live one on top would double the clock.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }

        findViewById<View>(R.id.close).apply { visibility = if (Prefs.showClose) View.VISIBLE else View.GONE; setOnClickListener { dismiss() } }
        findViewById<View>(R.id.settings).apply {
            visibility = if (Prefs.showSettings) View.VISIBLE else View.GONE
            setOnClickListener { openSettings() }
        }
        findViewById<View>(R.id.more).setOnClickListener { showMoreMenu(it) }
        findViewById<View>(R.id.lang_chip).setOnClickListener { showLanguagePicker() }
        modes.visibility = if (Prefs.showModes) View.VISIBLE else View.GONE
        val source = findViewById<MaterialButtonToggleGroup>(R.id.source)
        source.visibility = if (Prefs.showSource) View.VISIBLE else View.GONE
        source.check(if (Prefs.showSource && Prefs.online) R.id.source_online else R.id.source_device)
        source.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            Haptics.tick(findViewById(R.id.root), HapticFeedbackConstants.CLOCK_TICK)
            val on = id == R.id.source_online
            if (on == online) return@addOnButtonCheckedListener
            Prefs.online = on; screenLines = null
            // Re-run what is on screen with the other source.
            when (lens.mode) {
                LensView.Mode.TEXT -> enterText()
                LensView.Mode.TRANSLATE -> { lens.overlays = emptyList(); enterTranslate(engineOverride) }
                else -> selRectF?.let { onSelection(it, if (selText != null) "text" else area?.action ?: "text") }
            }
        }
        modes.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) { if (modes.checkedButtonId == View.NO_ID) enterSelect(); return@addOnButtonCheckedListener }
            Haptics.tick(findViewById(R.id.root), HapticFeedbackConstants.CLOCK_TICK)
            when (id) { R.id.mode_text -> enterText(); R.id.mode_translate -> enterTranslate() }
        }
        findViewById<View>(R.id.float_search).setOnClickListener {
            panel(BottomSheetBehavior.STATE_HALF_EXPANDED)
            query.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(query, 0)
        }
        findViewById<View>(R.id.float_text).setOnClickListener { if (lens.mode == LensView.Mode.TEXT) modes.clearChecked() else modes.check(R.id.mode_text); syncBar() }
        findViewById<View>(R.id.float_translate).setOnClickListener {
            if (lens.mode == LensView.Mode.TRANSLATE) modes.clearChecked()
            else { modes.check(R.id.mode_translate); syncBar() }
        }
        findViewById<View>(R.id.float_lang).setOnClickListener { showLanguagePicker() }
        findViewById<View>(R.id.float_live).setOnClickListener { startLiveTranslate() }
        findViewById<View>(R.id.float_transcribe).setOnClickListener { transcribeScreen() }
        ScreenButton.bind(findViewById(R.id.float_search_image))
        findViewById<View>(R.id.float_search_image).setOnClickListener {
            when (Prefs.screenButton) {
                "transcribe" -> transcribeScreen()
                "translate" -> modes.check(R.id.mode_translate)
                "chat" -> chat(whole = true)
                else -> searchImage(null)
            }
        }

        lens.onSelect = { newSelection(it) }
        lens.onEdit = { editSelection(it) }
        lens.onTapSelect = { square, x, y -> smartSelection(square, x, y) }
        lens.onText = { t -> showTextBar(t) }
        lens.onTextMoving = { textBar?.hide(Long.MAX_VALUE) }
        lens.onTextCleared = { textBar?.finish() }
        lens.onCode = { showCodes(listOf(it), true) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Back closes the results (not page history: result pages redirect, so going back
                // inside them can land on the same page again).
                if (webKind != null) { closeWeb(); return }
                if (lens.mode != LensView.Mode.SELECT || lens.selection != null) { modes.clearChecked(); enterSelect() } else dismiss()
            }
        })

        Shot.mark("views")
        if (org.quesel.BuildConfig.DEBUG) {
            val decor = window.decorView
            decor.viewTreeObserver.addOnDrawListener(object : android.view.ViewTreeObserver.OnDrawListener {
                private var done = false
                override fun onDraw() {
                    if (done) return
                    // Not removable while it is being dispatched, and the observer may be replaced.
                    done = true; Shot.mark("first draw"); decor.post { decor.viewTreeObserver.removeOnDrawListener(this) }
                }
            })
        }
        preRead()
        showIdle()
        intro()
        syncLanguage()
        Haptics.tick(findViewById(R.id.root), HapticFeedbackConstants.CONFIRM)
        if (Prefs.autoQr) scanScreenCodes()
        when (intent.getStringExtra("mode") ?: Prefs.onActivate) {
            "text" -> modes.check(R.id.mode_text)
            "translate" -> modes.check(R.id.mode_translate)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("refront", false)) return // brought back in front after the edge hold
        // A new capture while open (assistant gesture): start over with the new frame.
        setIntent(intent); recreate()
    }

    override fun onResume() { super.onResume(); resumedNow = true }
    override fun onPause() { super.onPause(); resumedNow = false }

    override fun onStop() {
        super.onStop()
        // Leaving = done; nothing lingers in memory. During the hold the launcher's own edge gesture
        // may briefly cover the overlay: the edge service brings it back (see EdgeService.release).
        if (!isChangingConfigurations && SystemClock.elapsedRealtime() > Shot.graceUntil) finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        gen++
        chatFill?.cancel(); chatFill = null
        if (current === this) { current = null; EdgeService.instance?.suspend(false); Shot.graceUntil = 0 }
        if (isFinishing) Net.persistCounters()
        if (::lens.isInitialized) lens.frame = null
        screenRead?.cancel(true)
        released = true; recycleIfIdle()
        synchronized(pixelLock) { pixelCache = null }
        web?.let { Web.release(it); it.stopLoading(); (it.parent as? ViewGroup)?.removeView(it); if (!Prefs.webKeepCookies) it.clearCache(true); it.destroy() }; web = null
        if (!Prefs.webKeepCookies) runCatching { Web.clearData() }
        // Only this overlay's own download prompts: the settings screen may still be listening.
        downloadListeners.forEach { Models.listeners -= it }; downloadListeners.clear()
        EntityFinder.clear()
    }

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * Inflates the panel's content on first use. With the "floating bar" style (the default) a
     * plain open never shows the panel, so its ~40 views (and the TextInputLayout's theme work)
     * are not paid for until the user selects something or opens the search field.
     */
    private fun ensureSheet() {
        if (sheetReady) return
        sheetReady = true
        findViewById<android.view.ViewStub>(R.id.sheet_stub)?.inflate()
        sheetContent = findViewById(R.id.sheet_content)
        _results = findViewById(R.id.results); _actions = findViewById(R.id.actions)
        _progress = findViewById(R.id.progress); _query = findViewById<TextInputEditText>(R.id.query).keepText()
        areaBar = findViewById(R.id.area_bar)
        areaTabs = AreaTabs(findViewById(R.id.area_tabs)) { g, items -> options(g, items) }
        aiChat = AiChat(this, _results, { id -> chat(id) }, { rect -> selectionJpeg(rect) }, ::recordAiChat)
        animateChildren(_results); animateChildren(_actions)
        sheetContent.updatePadding(bottom = bottomInset)
        // The collapsed height follows the rows above the progress bar (they change with the result page).
        _progress.addOnLayoutChangeListener { _, _, top, _, _, _, oldTop, _, _ -> if (top != oldTop && webKind == null) updatePeek() }
        // The keyboard's search key, or Enter from a hardware keyboard or a keyboard without one.
        _query.setOnEditorActionListener { _, a, e ->
            val enter = e?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && e.action == android.view.KeyEvent.ACTION_DOWN
            if (a == EditorInfo.IME_ACTION_SEARCH || enter) { submitQuery(); true } else false
        }
        findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.query_layout).setEndIconOnClickListener { submitQuery() }
        // Typing keeps the panel at half height (the field sits above the keyboard); drag up for more.
        _query.setOnFocusChangeListener { _, has -> if (has && sheet.state == BottomSheetBehavior.STATE_HIDDEN) panel(BottomSheetBehavior.STATE_HALF_EXPANDED) }
        findViewById<View>(R.id.web_close).setOnClickListener { closeWeb() }
        findViewById<View>(R.id.web_browser).setOnClickListener { web?.url?.let { open(it) } }
        if (idlePending) { idlePending = false; idleContent() }
        updatePeek()
        sheetView.post { updatePeek() }
    }

    /** The resting panel content: whole-screen actions and the hint. */
    private fun idleContent() {
        _results.removeAllViews()
        // Whole-screen actions (long screenshot, live translation, save, share) live in the More menu.
        setActions(
            Triple("Text", R.drawable.ic_text) { modes.check(R.id.mode_text) },
            Triple("Translate", R.drawable.ic_translate) { modes.check(R.id.mode_translate) },
            Triple("Search screen", R.drawable.ic_image_search) { searchImage(null) },
        )
        note("Circle, scribble or tap anything to select it.")
    }

    /**
     * Opens Quesel's settings, optionally at a page, and closes the overlay first so the captured
     * screenshot does not stay in memory behind it. [dismiss] recycles the frame when the activity
     * is destroyed; background work keeps it alive until it returns.
     */
    internal fun openSettings(open: String? = null) {
        val intent = Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (open != null) intent.putExtra("open", open)
        startActivity(intent)
        dismiss()
    }

    // ------------------------------------------------------------------ panel, bar, animations
    /** Shows the panel in [state]; the floating bar steps aside for it. */
    /**
     * Paints the panel. BottomSheetBehavior replaces the card's background with its own shape
     * drawable on first layout, tinted with a colour it resolves itself; on some Android 12 builds
     * that tint is nearly transparent and the frozen screen showed through the panel. Both the
     * card and that drawable get [color].
     */
    private fun paintSheet(color: Int = MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerLow)) {
        sheetView.setCardBackgroundColor(color)
        (sheetView.background as? com.google.android.material.shape.MaterialShapeDrawable)?.let {
            it.setTintList(null); it.fillColor = android.content.res.ColorStateList.valueOf(color)
        }
    }

    private fun panel(state: Int) {
        if (state != BottomSheetBehavior.STATE_HIDDEN) ensureSheet()
        paintSheet()
        if (state != BottomSheetBehavior.STATE_HIDDEN && morphOpen(state)) return
        if (state != BottomSheetBehavior.STATE_HIDDEN) bar(false)
        if (state == BottomSheetBehavior.STATE_HIDDEN && !sheet.isHideable) return
        sheet.state = state
    }

    /** While the bar grows into the panel: the panel's settled top, where it is held (-1: not morphing). */
    private var morphTop = -1

    /**
     * Floating bar to panel: the panel is placed where it will settle, clipped to the bar's
     * outline, and that outline grows into the panel's shape while the bar's content fades out
     * and the panel's fades in. Returns false (nothing done) when the bar is not showing.
     */
    private fun morphOpen(state: Int): Boolean {
        if (!Prefs.animations || sheet.state != BottomSheetBehavior.STATE_HIDDEN || floatBar.visibility != View.VISIBLE || floatBar.tag == HIDING) return false
        val ph = (sheetView.parent as View).height
        val target = when (state) {
            BottomSheetBehavior.STATE_HALF_EXPANDED -> (ph * (1 - sheet.halfExpandedRatio)).toInt()
            BottomSheetBehavior.STATE_EXPANDED -> sheet.expandedOffset
            else -> return false
        }
        val from = RectF()
        for (i in 0 until floatBar.childCount) floatBar.getChildAt(i).takeIf { it.visibility == View.VISIBLE }?.let {
            if (from.isEmpty) from.set(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
            else from.union(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
        }
        if (ph <= 0 || from.isEmpty) return false
        from.offset(floatBar.left.toFloat(), floatBar.top + floatBar.translationY - target) // in the settled panel's coordinates
        val w = sheetView.width.toFloat(); val bottom = (ph - target + dp(40)).toFloat() // rounded bottom corners end off screen
        val r0 = from.height() / 2; val r1 = dp(28).toFloat()
        val c0 = MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val c1 = MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerLow)
        val content = sheetContent
        val provider = sheetView.outlineProvider; val clip = sheetView.clipToOutline
        val cur = RectF(from); var rad = r0
        morphTop = target
        sheet.state = state
        sheetView.translationY = (target - sheetView.top).toFloat()
        content.alpha = 0f
        paintSheet(c0)
        sheetView.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) =
                o.setRoundRect(cur.left.toInt(), cur.top.toInt(), cur.right.toInt(), cur.bottom.toInt(), rad)
        }
        sheetView.clipToOutline = true
        floatBar.animate().cancel(); floatBar.tag = HIDING
        floatBar.animate().alpha(0f).setDuration(140).withEndAction {
            if (floatBar.tag == HIDING) { floatBar.visibility = View.GONE; floatBar.tag = null; floatBar.alpha = 1f; syncLanguage() }
        }.start()
        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600; interpolator = EMPHASIZED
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
        }.start()
        return true
    }

    /** Makes sure new results are visible: a collapsed or hidden panel opens halfway. */
    private fun raise() {
        if (sheet.state == BottomSheetBehavior.STATE_COLLAPSED || sheet.state == BottomSheetBehavior.STATE_HIDDEN) panel(BottomSheetBehavior.STATE_HALF_EXPANDED)
    }

    /** The resting state with nothing selected: collapsed panel, floating bar, or nothing. */
    private fun idlePanel() {
        if (!sheet.isHideable) { panel(BottomSheetBehavior.STATE_COLLAPSED); return }
        sheet.state = BottomSheetBehavior.STATE_HIDDEN
        bar(Prefs.panelAtStart)
    }

    private fun bar(show: Boolean) {
        val want = show && Prefs.floatingBar && !closing
        val shown = floatBar.visibility == View.VISIBLE && floatBar.tag != HIDING
        if (want == shown) return
        floatBar.animate().cancel()
        if (!Prefs.animations) { floatBar.visibility = if (want) View.VISIBLE else View.GONE; syncLanguage(); return }
        if (want) {
            floatBar.tag = null; floatBar.visibility = View.VISIBLE
            floatBar.alpha = 0f; floatBar.translationY = dp(32).toFloat()
            floatBar.animate().alpha(1f).translationY(0f).setDuration(420).setInterpolator(EMPHASIZED).start()
            syncLanguage()
        } else {
            floatBar.tag = HIDING
            floatBar.animate().alpha(0f).translationY(dp(32).toFloat()).setDuration(150).setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction { if (floatBar.tag == HIDING) { floatBar.visibility = View.GONE; floatBar.tag = null; syncLanguage() } }.start()
        }
    }

    /** The bar's Text / Translate icons show the current mode; the mode's extra buttons unfold beside them. */
    private fun syncBar() {
        codeChips.sync()
        findViewById<MaterialButton>(R.id.float_text).isChecked = lens.mode == LensView.Mode.TEXT
        findViewById<MaterialButton>(R.id.float_translate).isChecked = lens.mode == LensView.Mode.TRANSLATE
        val transcribe = findViewById<MaterialButton>(R.id.float_transcribe)
        val lang = findViewById<View>(R.id.float_lang)
        val live = findViewById<View>(R.id.float_live)
        val wantText = lens.mode == LensView.Mode.TEXT
        val wantTranslate = lens.mode == LensView.Mode.TRANSLATE
        // On a narrow screen (320 dp) the mode's buttons and the search field do not fit with
        // their labels: Transcribe shows its icon alone, the language its target, and live
        // translation stays in the More menu.
        val narrow = resources.configuration.screenWidthDp <= NARROW_DP
        val wantLive = wantTranslate && EdgeService.instance != null && resources.configuration.screenWidthDp > 320
        val changed = (transcribe.visibility == View.VISIBLE) != wantText ||
            (lang.visibility == View.VISIBLE) != wantTranslate || (live.visibility == View.VISIBLE) != wantLive
        val labelChanged = findViewById<MaterialButton>(R.id.float_lang).text?.toString() != barLanguageLabel()
        animateBar(changed || labelChanged)
        transcribe.text = if (narrow) null else "Transcribe"
        transcribe.iconPadding = if (narrow) 0 else dp(4)
        transcribe.visibility = if (wantText) View.VISIBLE else View.GONE
        lang.visibility = if (wantTranslate) View.VISIBLE else View.GONE
        live.visibility = if (wantLive) View.VISIBLE else View.GONE
        applyLanguage()
    }

    // ------------------------------------------------------------------ language control
    private fun languageLabel() = MtLanguages.pairLabel(translateSource, Prefs.targetLang)

    /** "Auto → EN", or just the target on a narrow bar where the full label does not fit. */
    private fun barLanguageLabel() = if (resources.configuration.screenWidthDp <= NARROW_DP)
        Prefs.targetLang.substringBefore('-').uppercase(Locale.ROOT) else languageLabel()

    private fun floatBarShowing(): Boolean = Prefs.floatingBar && ::floatBar.isInitialized &&
        floatBar.visibility == View.VISIBLE && floatBar.tag != HIDING

    /** Animates a change of the bar's width or contents, when the bar is there to animate. */
    private fun animateBar(change: Boolean) {
        if (change && Prefs.animations && floatBarShowing() && floatBar.isLaidOut) {
            TransitionManager.beginDelayedTransition(floatBar, AutoTransition().setDuration(180))
        }
    }

    /**
     * Shows "Auto → EN" (or a fixed source) on the sheet's chip or the bar's language button.
     * In the floating bar the island keeps its right edge and the search field keeps its left
     * edge: the island only changes width, animated, to fit the language label.
     */
    private fun syncLanguage() {
        if (!::floatBar.isInitialized) return
        animateBar(findViewById<MaterialButton>(R.id.float_lang).text?.toString() != barLanguageLabel())
        applyLanguage()
    }

    private fun applyLanguage() {
        val active = lens.mode == LensView.Mode.TRANSLATE
        val label = languageLabel()
        val chip = findViewById<MaterialButton>(R.id.lang_chip)
        chip.text = label
        chip.contentDescription = "Translation language, $label"
        // The floating bar carries the control itself while it is on screen; the sheet uses the chip.
        chip.visibility = if (active && !floatBarShowing()) View.VISIBLE else View.GONE
        val button = findViewById<MaterialButton>(R.id.float_lang)
        button.text = barLanguageLabel()
        button.contentDescription = "Translation language, $label"
    }

    /** The language picker; the target is stored in Prefs, the source lives for this overlay only. */
    private fun showLanguagePicker() {
        val engine = translateEngine ?: runCatching { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        LanguagePicker.show(this, engine, translateSource) { source, target ->
            var changed = false
            if (target != null && Prefs.targetLang != target) { Prefs.put("target_lang", target); changed = true }
            if (target == null && translateSource != source) { translateSource = source; changed = true }
            syncLanguage()
            if (changed) retranslate()
        }
    }

    /** Re-runs the current translation after the source or target changed. */
    private fun retranslate() {
        when {
            lens.mode == LensView.Mode.TRANSLATE -> { lens.overlays = emptyList(); enterTranslate(engineOverride) }
            selText != null -> translateText(selText!!, engineOverride)
            selRectF != null -> onSelection(selRectF!!, "translate")
        }
    }

    /** Opening: the screen glows up from the edge, the controls slide in. */
    private fun intro() {
        if (!Prefs.animations) return
        lens.intro()
        findViewById<View>(R.id.top).apply {
            alpha = 0f; translationY = -dp(16).toFloat()
            animate().alpha(1f).translationY(0f).setStartDelay(120).setDuration(400).setInterpolator(EMPHASIZED).start()
        }
        if (!sheet.isHideable) sheetView.apply {
            translationY = dp(140).toFloat()
            animate().translationY(0f).setDuration(500).setInterpolator(EMPHASIZED).start()
        }
    }

    /** Closes with the controls sliding away and the frozen screen fading into the live one. */
    internal fun dismiss() {
        if (closing) return
        closing = true; smartGen++
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(window.decorView.windowToken, 0)
        if (!Prefs.animations) { finish(); return }
        sheetView.animate().translationY(dp(220).toFloat()).setDuration(260).setInterpolator(android.view.animation.AccelerateInterpolator()).start()
        floatBar.animate().translationY(dp(40).toFloat()).alpha(0f).setDuration(210).start()
        findViewById<View>(R.id.top).animate().alpha(0f).translationY(-dp(16).toFloat()).setDuration(210).start()
        findViewById<View>(R.id.root).animate().alpha(0f).setStartDelay(60).setDuration(260)
            .setInterpolator(android.view.animation.AccelerateInterpolator()).withEndAction { finish() }.start()
    }

    private var quietAdds = false

    /** New result cards and option chips fade and rise in, slightly staggered. */
    private fun animateChildren(g: ViewGroup) {
        if (!Prefs.animations) return
        g.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) {
                if (quietAdds) return
                val i = (parent as ViewGroup).indexOfChild(child).coerceAtMost(6)
                child.alpha = 0f; child.translationY = dp(8).toFloat()
                child.animate().alpha(1f).translationY(0f).setStartDelay(i * 36L).setDuration(280)
                    .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            }
            override fun onChildViewRemoved(parent: View, child: View) { child.animate().cancel() }
        })
    }

    /** In half height the panel runs past the screen bottom: end the page where the screen ends. */
    private fun fitWeb() {
        if (!sheetReady) return
        val host = findViewById<View>(R.id.web_host)
        val off = if (webKind == null) 0 else maxOf(0, sheetView.bottom - (sheetView.parent as View).height)
        val lp = host.layoutParams as LinearLayout.LayoutParams
        if (lp.bottomMargin != off) { lp.bottomMargin = off; host.layoutParams = lp }
    }

    /** Over the result page only the header drags the panel; the page itself scrolls. */
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN && ::sheet.isInitialized) {
            sheet.isDraggable = webKind == null || !sheetReady || run {
                val host = findViewById<View>(R.id.web_host); val loc = IntArray(2); host.getLocationOnScreen(loc)
                e.rawY < loc[1] || e.rawY >= loc[1] + host.height
            }
        }
        return super.dispatchTouchEvent(e)
    }

    /** Starts reading the whole screen on device in the background as soon as the overlay opens. */
    private fun preRead() {
        appRead = org.quesel.capture.ScreenText.take()
        if (frame == null || !Prefs.preRead || !LocalOcr.ready || (online && CloudOcr.ready)) return
        val fut = java.util.concurrent.CompletableFuture<List<TextLine>>()
        screenRead = fut
        syncReading()
        fut.whenComplete { _, _ -> App.ui { if (!isDestroyed) syncReading() } }
        runEager {
            val t0 = SystemClock.elapsedRealtime()
            try {
                fut.complete(withAppText(withPixels { TallOcr.run(it, 1600, appSkip) }))
                Shot.mark("pre-read ${SystemClock.elapsedRealtime() - t0} ms")
            } catch (e: Throwable) { fut.completeExceptionally(e) }
        }
    }

    /** The apps' own text if it has arrived (it takes tens of milliseconds); null if there is none. */
    private fun appLines(): List<TextLine>? = appRead?.getNow(null)?.lines?.takeIf { it.isNotEmpty() }

    /** OCR skips boxes the apps' own text already covers (asked after detection, when it has usually arrived). */
    private val appSkip: (org.quesel.core.ocr.Quad) -> Boolean = { q -> appLines()?.let { org.quesel.capture.ScreenText.covered(it, q) } == true }

    /** [ocr] lines with the apps' own text in front of them (waits briefly for it; background only). */
    private fun withAppText(ocr: List<TextLine>): List<TextLine> {
        val app = appRead?.let { runCatching { it.get(1, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() }?.lines.orEmpty()
        return org.quesel.capture.ScreenText.merge(app, ocr)
    }

    /** The pre-read lines, waiting for them if the read is still running; null if there are none. */
    private fun advanceLines(): List<TextLine>? = screenRead?.let { runCatching { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() }

    private fun updatePeek() {
        if (!sheetReady) return
        val pv = _progress
        sheet.peekHeight = pv.top + pv.height + dp(12) + bottomInset
    }

    // ------------------------------------------------------------------ async helper
    private fun <T> work(label: String?, task: () -> T, watch: List<SelectionAreas.Area> = emptyList(),
                         done: (Result<T>) -> Unit) {
        val my = ++gen
        busyAreas = watch
        busy(true, label)
        bg {
            val r = runCatching(task)
            App.ui { if (my == gen && !isDestroyed) { busy(false, null); done(r) } }
        }
    }

    /**
     * [work] for a task that can stop early: [task] gets a check for whether its result is still
     * wanted, so a superseded upload does not continue after the user chose another provider or
     * closed the overlay.
     */
    internal fun <T> workGuarded(label: String?, task: (isCurrent: () -> Boolean) -> T,
                                 watch: List<SelectionAreas.Area> = emptyList(), done: (Result<T>) -> Unit) {
        val my = ++gen
        busyAreas = watch
        busy(true, label)
        bg {
            val r = runCatching { task { my == gen && !released } }
            App.ui { if (my == gen && !isDestroyed) { busy(false, null); done(r) } }
        }
    }

    /**
     * A check that the same area, with the same region and action, is still current and the mode
     * is unchanged. A download prompt's retry uses it so its captured selection is not applied to
     * another area or to a selection the user has since changed.
     */
    internal fun selectionGuard(): () -> Boolean {
        val area = areas.current
        val rect = area?.let { RectF(it.rectF) }
        val action = area?.action
        val mode = lens.mode
        return {
            !released && areas.current === area && lens.mode == mode &&
                (area == null || (area.action == action && area.rectF == rect))
        }
    }

    private var busyNow = false

    /** The edge light runs while anything is being read or fetched, the screen read included. */
    /** The reading light/scan: only in Text mode, while the screen is still being read. */
    private fun syncReading() { lens.reading = lens.mode == LensView.Mode.TEXT && (busyNow || screenRead?.isDone == false) }

    private fun busy(on: Boolean, label: String?) {
        if (on && label != null) { results.removeAllViews(); note(label) } // inflates the panel
        if (sheetReady) progress.visibility = if (on) View.VISIBLE else View.INVISIBLE
        lens.busy = on; busyNow = on; syncReading()
    }

    // ------------------------------------------------------------------ modes
    private fun enterSelect() {
        gen++; smartGen++; busy(false, null)
        textBar?.finish(); lens.mode = LensView.Mode.SELECT; syncReading()
        lens.overlays = emptyList()
        showIdle(); syncBar()
    }

    private fun showIdle() {
        gen++; busy(false, null); smartGen++; adding = false; lens.addMode = false
        codeChips.clearAreas(); areas.clear(); syncAreas(); selText = null
        lens.setSelection(null); unreveal()
        selectionMenu.hide()
        // A hidden panel is not inflated: its content is shown when ensureSheet() first runs.
        if (!sheetReady && sheet.state != BottomSheetBehavior.STATE_HIDDEN) ensureSheet()
        if (sheetReady) idleContent() else idlePending = true
        idlePanel()
    }

    /** Live translation runs in the edge service after this overlay closes (on device only). */
    internal fun startLiveTranslate() {
        val svc = EdgeService.instance ?: return
        if (!LocalOcr.ready) {
            raise()
            downloadPrompt(LocalOcr.missing(), "Live translation needs on-device text recognition") { startLiveTranslate() }
            return
        }
        val target = Prefs.targetLang
        if (Models.installedPacks().none { it.kind == "mt" }) {
            raise()
            downloadPrompt(org.quesel.ml.LocalMt.suggest(null, target), "Translate live on device") { startLiveTranslate() }
            return
        }
        // The live pill grows out of the floating bar's island; the overlay closes once it shows.
        val island = findViewById<ViewGroup>(R.id.float_island)
        val handOver = { island.visibility = View.INVISIBLE; dismiss() }
        val from = if (floatBarShowing() && island.isLaidOut) org.quesel.capture.LiveControl.originOf(island) { handOver() } else null
        if (!EdgeModes.startLiveTranslate(svc, from)) {
            toast(if (EdgeModes.longActive) "A long screenshot is still running" else "Live translation could not start")
            return
        }
        if (from == null) dismiss() else island.postDelayed({ handOver() }, 800)
    }

    private fun withScreenText(partial: Boolean = false, next: (List<TextLine>) -> Unit) {
        screenLines?.let { next(it); return }
        val f = frame ?: return
        val t0 = SystemClock.elapsedRealtime(); val sent0 = Net.sent.get()
        // A long screenshot would be shrunk to unreadable text by the online API: read it on device.
        val tall = f.height > f.width * 5 / 2
        val cloudReady = online && CloudOcr.ready
        val cloud = cloudReady && !tall
        if (online && !cloudReady) { results.removeAllViews(); onlineSetupHint("Online text recognition needs a Google Cloud API key with the Vision API enabled. Using on-device recognition.") }
        val pre = screenRead?.takeIf { !cloud && !it.isCompletedExceptionally && !it.isCancelled }
        fun got(lines: List<TextLine>, how: String) {
            screenLines = lines
            Shot.mark("screen OCR ${lines.size} lines")
            status((if (cloud) "Google Cloud Vision" else "On-device OCR") + " · ${lines.size} lines · $how" +
                if (cloudReady && tall) " · long image read on device" else "")
            if (!cloud && LocalOcr.mostlyUnreadable) scriptHint()
            next(lines)
        }
        // Read in advance: answer at once.
        if (pre != null && pre.isDone) { got(pre.get(), "read in advance"); return }
        // The apps' own text: the whole answer when nothing can read pictures, otherwise shown
        // at once (when [partial] is wanted) while the pictures are read.
        val app = appLines()
        if (app != null && !cloud && !LocalOcr.ready) { got(app, "the apps' own text"); return }
        if (app != null && partial) { status("The apps' own text · ${app.size} lines · reading pictures…"); next(app) }
        work(if (cloud) "Reading text online…" else if (tall) "Reading the long screenshot on device…"
            else if (app != null) "Reading text in pictures…" else "Reading text on device…", {
            if (cloud) { val side = 1600; val s = minOf(1f, side / maxOf(f.width, f.height).toFloat())
                withAppText(CloudOcr.run(jpegOf(f, null, side, 90), 1f / s)) }
            else advanceLines() ?: withAppText(withPixels { TallOcr.run(it, 1600, appSkip) })
        }) { r ->
            r.onSuccess { lines ->
                got(lines, "${SystemClock.elapsedRealtime() - t0} ms · ${Formatter.formatShortFileSize(this, Net.sent.get() - sent0)} sent")
            }.onFailure { fail(it) { withScreenText(partial, next) } }
        }
    }

    /**
     * [l] cut to the characters whose centre lies between [x0] and [x1] ([left], [width]: the
     * line's frame x and width), so the text matches what the selection border shows.
     */
    private fun clipChars(l: TextLine, left: Float, width: Float, x0: Float, x1: Float): TextLine? {
        val t = l.text; val pos = l.charPos
        if (pos.size != t.length) return l.takeIf { left >= x0 && left + width <= x1 }
        val keep = StringBuilder(); val kept = ArrayList<Float>()
        for (k in t.indices) if (left + width * pos[k] in x0..x1) {
            if (t[k] == ' ' && (keep.isEmpty() || keep.last() == ' ')) continue
            keep.append(t[k]); kept += pos[k]
        }
        while (keep.isNotEmpty() && keep.last() == ' ') { keep.setLength(keep.length - 1); kept.removeAt(kept.size - 1) }
        if (keep.isEmpty()) return null
        return if (keep.length == t.length) l else TextLine(keep.toString(), l.quad, l.confidence, kept.toFloatArray())
    }

    /** The translator the On device / Online switch selects (null: the settings' engine chain). */
    private fun sourceTranslator(): String? {
        if (!Prefs.showSource) return null
        if (!online) return "local"
        val pref = Prefs.translateEngine.takeIf { it != "local" && Engines.translatorReady(it) }
        return pref ?: Engines.TRANSLATORS.firstOrNull { it != "local" && Engines.translatorReady(it) }
            ?: throw java.io.IOException("No online translator is set up: add a DeepL, Google Cloud or Microsoft key in Settings → Translation, " +
                "or use Google Translate / Google Lens below.")
    }

    /** Whether translating a selection could reach an online translator (the same route [translateText] takes). */
    private fun translationMayUpload(): Boolean {
        val chosen = runCatching { sourceTranslator() }.getOrElse { return false } // no translator set up: nothing is sent
        return if (chosen != null) chosen != "local"
        else listOf(Prefs.translateEngine, Prefs.translateFallback).any { it != "local" && it != "none" }
    }

    private fun onlineSetupHint(text: String) = card(text, "Settings") { openSettings() }

    /** JPEG of (a region of) [f], longest side at most [maxSide]: what online recognition uploads. */
    private fun jpegOf(f: Bitmap, r: Rect?, maxSide: Int, quality: Int): ByteArray {
        val rect = r ?: Rect(0, 0, f.width, f.height)
        val scaled = scaledCrop(f, rect, maxSide)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        scaled.recycle()
        return out.toByteArray()
    }

    /** Many boxes looked like text but no enabled script model could read them. */
    private fun scriptHint() = card("Some text here is in a script that is not enabled (on: ${Prefs.ocrScripts.joinToString()}). " +
        "Add Cyrillic, CJK, Arabic, … under On-device models.", "Models") { openSettings("models") }

    private fun enterText() {
        gen++; busy(false, null); adding = false; lens.addMode = false
        codeChips.clearAreas(); areas.clear(); syncAreas()
        lens.mode = LensView.Mode.TEXT; syncBar(); syncReading()
        lens.setSelection(null); unreveal(); selectionMenu.hide()
        withScreenText(partial = true) { lines ->
            lens.words = textWordsOf(lines)
            setActions(Triple("Select all", R.drawable.ic_select_all) { lens.selectAllText() })
            if (lines.isEmpty()) { reject(); note("No text found on screen."); raise() } else note("Tap or drag over words to select text.")
        }
    }

    /** Every text on screen in one card, in reading order: the bar's Transcribe and the screen button. */
    private fun transcribeScreen() {
        withScreenText { lines ->
            // The captured status bar (clock, carrier) is not part of the app's text.
            val text = ScreenTranscription.text(lines.filter { it.quad.bounds()[1] >= statusBarH })
            if (text.isBlank()) { reject(); note("No text found on screen."); raise(); return@withScreenText }
            results.removeAllViews(); section("Transcription")
            textCard(text, share = true)
            panel(BottomSheetBehavior.STATE_HALF_EXPANDED)
        }
    }

    /** Lines worth translating: not in the captured status bar, and containing real words. */
    private fun translatable(lines: List<TextLine>): List<TextLine> = lines.filter { l ->
        val b = l.quad.bounds()
        b[1] >= statusBarH && l.text.count { it.isLetter() } >= 2 && l.confidence >= 0.5f
    }

    private fun enterTranslate(engine: String? = null) {
        engineOverride = engine
        translateEngine = engine ?: runCatching { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        gen++; busy(false, null); adding = false; lens.addMode = false
        codeChips.clearAreas(); areas.clear(); syncAreas()
        textBar?.finish(); lens.mode = LensView.Mode.TRANSLATE; syncBar(); syncReading()
        lens.setSelection(null); unreveal(); selectionMenu.hide()
        // Translations are drawn over the screen: the panel only opens by itself when it is always shown.
        if (!sheet.isHideable) panel(BottomSheetBehavior.STATE_COLLAPSED)
        withScreenText { all ->
            val blocks = TextLayout.groupBlocks(translatable(all))
            if (blocks.isEmpty()) { reject(); note("No text found on screen."); return@withScreenText }
            val f = frame ?: return@withScreenText
            val t0 = SystemClock.elapsedRealtime()
            val sent0 = Net.sent.get()
            // One overlay per block: a fallback engine after a partial failure reports blocks again.
            val shown = arrayOfNulls<LensView.Overlay>(blocks.size)
            val g = gen + 1 // the generation work() is about to start
            work("Translating…", {
                val ov = withPixels { img -> blocks.map { b -> OverlayStyle.overlayFor(img, b, "") } }
                val texts = blocks.map { Paragraphs.paragraph(it.lines) }
                Translation.translate(texts, engine = engine ?: sourceTranslator(), source = translateSource) { i, text ->
                    if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "block $i translated: ${texts[i].length} to ${text.length} chars")
                    val o = ov[i].let { LensView.Overlay(it.rect, text, it.bg, it.fg, it.lineH, it.angle) }
                    App.ui {
                        if (g != gen || isDestroyed) return@ui
                        shown[i] = o; lens.overlays = shown.filterNotNull(); lens.showOverlays = true
                        Shot.mark("block ${i + 1}/${blocks.size}")
                    }
                }
            }) { r ->
                r.onSuccess { out ->
                    val from = out.source?.let { Locale(it).displayLanguage } ?: "detected language"
                    val to = Locale(Prefs.targetLang).displayLanguage
                    results.removeAllViews()
                    if (out.engine == "none") {
                        if (LocalOcr.mostlyUnreadable) scriptHint() else note("The text is already in $to.")
                        translatorChips(null, { e -> enterTranslate(e) }, "Google Lens") { searchImage(null, "google", picked = true) }
                    }
                    else {
                        status("$from → $to · ${Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine} · ${SystemClock.elapsedRealtime() - t0} ms · ${Formatter.formatShortFileSize(this, Net.sent.get() - sent0)} sent")
                        HistoryStore.record(source, HistoryKind.TRANSLATE_SCREEN, out.engine, out.texts.joinToString("\n\n"),
                            from = out.source.orEmpty(), to = Prefs.targetLang, frame = frame)
                        note("Tap the screen to compare with the original.")
                        translatorChips(out.engine, { e -> lens.overlays = emptyList(); enterTranslate(e) }, "Google Lens") { searchImage(null, "google", picked = true) }
                        textCard(out.texts.joinToString("\n\n"))
                    }
                }.onFailure { e -> fail(e) { enterTranslate(engine) }
                    translatorChips(engine, { x -> enterTranslate(x) }, "Google Lens") { searchImage(null, "google", picked = true) } }
            }
        }
    }

    // ------------------------------------------------------------------ selection
    /** The selection the frozen screen is moved up for, so the panel does not cover it. */
    private var revealed: RectF? = null

    /** Slides the frozen screen up so the selection stays visible above the opening panel. */
    private fun reveal(r: RectF) { revealed = r; follow(panelTarget(), animate = true) }

    private fun unreveal() { revealed = null; follow(0, animate = true) }

    /** A new gesture selection: by default it replaces every area; "Add another area" appends one. */
    private fun newSelection(r: RectF, after: (() -> Unit)? = null, add: Boolean = adding) {
        adding = false; lens.addMode = false
        if (add && !areas.canAdd) return
        val wasBusy = busyNow
        // Changing the selection cancels any read, upload or answer still in flight for the old set.
        gen++; busy(false, null)
        if (add) {
            val old = areas.current
            if (wasBusy) markInterrupted(old)
            old?.panel?.stash(results)
            if (webKind != null) closeWeb(quiet = true)
        }
        if (add) areas.add(r, Prefs.afterSelect)
        else {
            // The chips are canvas children, not part of the Area objects: remove the old ones
            // before replace() drops those objects.
            codeChips.clearAreas()
            areas.replace(r, Prefs.afterSelect)
        }
        syncAreas(); onSelection(r, after = after)
    }

    private fun editSelection(r: RectF) {
        val a = areas.current ?: return
        // A changed region cancels any read, upload or answer still in flight for the old region.
        gen++; busy(false, null)
        a.rectF = RectF(r)
        syncAreas(); onSelection(r)
    }

    /** "Add another area": the next circle, scribble or tap makes a new area, up to the cap. */
    private fun startAdd() {
        if (!areas.canAdd) return; adding = true; lens.addMode = true
        toast("Circle, scribble or tap the next area")
        unreveal(); idlePanel()
    }

    /** One tab per area (with a close icon) once there are several. */
    private fun syncAreas() {
        lens.areas = areas.areas.map { RectF(it.rectF) }; lens.active = areas.active.coerceAtLeast(0)
        if (sheetReady) areaBar.visibility = if (areas.size > 1) View.VISIBLE else View.GONE
        if (sheetReady && areas.size > 1) areaTabs.render(areas, { switchArea(it) }, { removeArea(it) }, { showIdle() })
        codeChips.sync()
    }

    /**
     * Marks an area whose running action was cancelled by a switch. A local read may run again
     * by itself; an online action only runs again when the user taps "Run again".
     */
    private fun markInterrupted(a: SelectionAreas.Area?) {
        a ?: return
        a.state = if (localOnly(a.action)) SelectionAreas.AreaState.NEEDS_RERUN else SelectionAreas.AreaState.INTERRUPTED
    }

    /** Whether repeating [action] stays on the device (no upload). */
    private fun localOnly(action: String): Boolean {
        val cloud = online && CloudOcr.ready && Net.allowed(Net.OCR)
        return when (action) {
            "none" -> true
            "image" -> false
            "translate" -> !cloud && !translationMayUpload()
            else -> !cloud
        }
    }

    /** Switches the panel and the screen outline to another area, saving the one being left. */
    private fun switchArea(i: Int) {
        val to = areas.areas.getOrNull(i) ?: return
        if (i == areas.active) return
        adding = false; lens.addMode = false
        val from = areas.current
        val wasBusy = busyNow
        if (webKind != null) closeWeb(quiet = true)
        if (wasBusy) markInterrupted(from)
        // A pending smart selection belongs to the area it started in, even if the next one has
        // exactly the same bounds.
        gen++; smartGen++; busy(false, null)
        from?.panel?.stash(results)
        areas.active = i; selText = to.text
        lens.setSelection(RectF(to.rectF)); syncAreas(); reveal(to.rectF)
        setSelectionActions(); panel(BottomSheetBehavior.STATE_HALF_EXPANDED)
        if (to.state == SelectionAreas.AreaState.NEEDS_RERUN) { to.state = SelectionAreas.AreaState.FRESH; onSelection(RectF(to.rectF), to.action) } else showResults(to)
    }

    /** Removes one area from its tab's close icon; removing the last one clears the selection. */
    private fun removeArea(i: Int) {
        adding = false; lens.addMode = false
        val gone = areas.areas.getOrNull(i) ?: return
        val wasActive = i == areas.active
        // Only work that uses the removed area (its own, or an upload of all areas) is cancelled;
        // another area's running read or upload is left alone.
        val affected = wasActive || (busyNow && gone in busyAreas)
        if (affected) { gen++; busy(false, null) }
        if (wasActive) smartGen++
        if (wasActive && webKind != null) closeWeb(quiet = true)
        areas.remove(i)
        codeChips.drop(gone)
        if (areas.size == 0) { showIdle(); return }
        syncAreas()
        if (!wasActive) {
            if (affected) {
                // The active area's all-areas page was stopped; its own views are still in the
                // panel, so just drop the page and say why nothing arrives.
                if (webKind != null) closeWeb()
                results.removeAllViews()
                note("The action on all areas was interrupted when an area was removed.")
            }
            setSelectionActions(); return
        }
        val a = areas.current ?: return
        selText = a.text
        lens.setSelection(RectF(a.rectF)); setSelectionActions(); reveal(a.rectF); showResults(a)
    }

    /** Restores the area's panel views, its result page and any interrupted-action notice. */
    private fun showResults(a: SelectionAreas.Area) {
        selText = a.text; quietAdds = true; val empty = a.panel.restore(results); quietAdds = false
        if (empty) note("Choose what to do with area ${areas.active + 1}.")
        if (a.state == SelectionAreas.AreaState.INTERRUPTED) {
            a.state = SelectionAreas.AreaState.FRESH
            val what = when (a.action) { "image" -> "image search"; "translate" -> "translation"; else -> "text read" }
            card("The $what was interrupted when you switched areas.", "Run again") {
                if (areas.current === a) onSelection(a.rectF, a.action)
            }
        }
        a.panel.page?.let { p ->
            // A custom endpoint has no page: show its provider row above the restored answer card.
            if (p.kind == SelectionAreas.PageKind.CHAT && p.url.isEmpty()) chatPanel(p.current, p.providers, p.pick)
            else { showWeb(p.kind.id, p.providers, p.current, p.pick); loadWeb(p.url) }
        }
    }

    /**
     * Keeps the selection above a panel whose top edge is at [sheetTop] (0: as now). Follows the
     * panel as it moves, so pulling it down also brings the screen back down; the frozen screen
     * never moves further than the panel covers, or the live screen would show below it.
     */
    private fun follow(sheetTop: Int = 0, animate: Boolean = false) {
        val host = findViewById<View>(R.id.canvas_host)
        val h = host.height.toFloat(); if (h <= 0f) return
        val top = (if (sheetTop > 0) sheetTop.toFloat() else sheetView.top + sheetView.translationY)
            .let { if (sheet.state == BottomSheetBehavior.STATE_HIDDEN && sheetTop == 0) h else it }
        val r = revealed?.let { lens.mapToView(it) }
        val shift = if (r == null) 0f else (r.bottom - (top - dp(16))).coerceIn(0f, maxOf(0f, minOf(r.top - dp(72), h - top - dp(28))))
        host.animate().cancel()
        if (animate) host.animate().translationY(-shift).setDuration(300).setInterpolator(EMPHASIZED)
            .withEndAction { selectionMenu.reposition() }.start()
        else { host.translationY = -shift; selectionMenu.reposition() }
    }

    /** Where the panel's top edge will be once it settles (0 if unknown). */
    private fun panelTarget(): Int {
        val ph = (sheetView.parent as View).height
        return when (sheet.state) {
            BottomSheetBehavior.STATE_HALF_EXPANDED -> (ph * (1 - sheet.halfExpandedRatio)).toInt()
            BottomSheetBehavior.STATE_EXPANDED -> sheet.expandedOffset
            BottomSheetBehavior.STATE_COLLAPSED -> ph - sheet.peekHeight
            BottomSheetBehavior.STATE_HIDDEN -> ph
            else -> 0
        }
    }

    /**
     * A region was selected (or re-selected). [action] is what to do with it right away:
     * "text" reads it, "translate" reads and translates it, "image" searches it, "none" only
     * offers the actions. QR codes are looked for in every case except "none".
     */
    private fun onSelection(r: RectF, action: String = Prefs.afterSelect, after: (() -> Unit)? = null) {
        val f = frame ?: return
        val a = areas.current ?: return
        // A result page belongs to the old rectangle/action: drop it before anything else runs.
        if (a.panel.page != null) { a.panel.page = null; if (webKind != null) closeWeb(quiet = true) }
        a.rectF = RectF(r); a.text = null; a.action = action; selText = null
        val rect = a.rect
        setSelectionActions()
        panel(BottomSheetBehavior.STATE_HALF_EXPANDED)
        reveal(RectF(r))
        when (action) {
            "none" -> { results.removeAllViews(); note("Choose what to do with the selection."); after?.invoke(); return }
            "image" -> { results.removeAllViews(); searchImage(rect); after?.invoke(); return }
        }
        // A tall stitched frame would be shrunk to unreadable text by the online API: read it on device.
        val cloud = online && CloudOcr.ready && Net.allowed(Net.OCR) && f.height <= f.width * 5 / 2
        val wantText = action == "text" || action == "translate"
        val full = Rect(0, 0, f.width, f.height)
        // Text already read for the whole screen (Text mode, or read in advance) answers at once,
        // and so does the apps' own text where it covers the selection.
        val known = screenLines
        val pre = screenRead?.takeIf { known == null && !cloud && !it.isCompletedExceptionally && !it.isCancelled }
        val appHit = if (wantText && known == null && pre?.isDone != true) appLines()?.let { inside(it, full, rect) }?.takeIf { it.isNotEmpty() } else null
        val ocr = wantText && (cloud || LocalOcr.ready || appHit != null)
        val t0 = SystemClock.elapsedRealtime(); val sent0 = Net.sent.get()
        val quick = ocr && (known != null || pre?.isDone == true || appHit != null)
        var fromScreen = false
        val g = gen + 1 // the generation work() is about to start
        work(if (ocr && !quick) (if (cloud) "Reading the selection online…" else "Looking at the selection on device…") else null, {
            // A tap during the pre-read answers a square, is then refined to the object box and
            // answers again: stop the superseded run instead of letting two OCRs compete for cores.
            if (g != gen) throw CancellationException("selection superseded")
            val tA = SystemClock.elapsedRealtime()
            val img = pixelsFast(rect)
            val tB = SystemClock.elapsedRealtime()
            // Codes are looked for alongside the text, not before it: a thorough scan of a large
            // region alone takes about as long as reading it. Large regions get the quick scan.
            val codesF = java.util.concurrent.CompletableFuture.supplyAsync({
                Qr.scan(img, 1f, rect.left.toFloat(), rect.top.toFloat(), thorough = img.width * img.height < 600_000)
            }, App.io)
            val whole = appHit ?: (if (ocr) known ?: pre?.let { advanceLines() } else null)
                ?.let { inside(it, full, rect) }?.takeIf { it.isNotEmpty() }
            fromScreen = whole != null
            // Not found there (small text the whole-screen pass missed): read the selection itself,
            // with a margin, since text touching the crop edge is often not detected.
            val m = dp(14)
            val padded = Rect(maxOf(0, rect.left - m), maxOf(0, rect.top - m), minOf(f.width, rect.right + m), minOf(f.height, rect.bottom + m))
            val lines = if (!ocr) null else whole ?: if (!cloud && !LocalOcr.ready) emptyList() else inside(
                if (cloud) CloudOcr.run(jpegOf(f, padded, 1600, 90), 1f / minOf(1f, 1600f / maxOf(padded.width(), padded.height())))
                else LocalOcr.run(if (padded == rect) img else pixelsFast(padded), 1280, cancelled = { g != gen }), padded, rect)
            if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "selection: pixels ${tB - tA} ms, text ${SystemClock.elapsedRealtime() - tB} ms")
            if (g != gen) throw CancellationException("selection superseded")
            // Text found: show it now and add any codes when their scan ends. Otherwise the codes
            // are the answer (or decide the "nothing found" note): wait for them.
            if (!lines.isNullOrEmpty()) {
                codesF.thenAccept { cs -> if (cs.isNotEmpty()) App.ui { if (g == gen && !isDestroyed) { showCodes(cs, false); codeChips.add(cs, a) } } }
                emptyList<Code>() to lines
            } else codesF.get() to lines
        }, watch = listOf(a)) { res ->
            results.removeAllViews()
            res.onFailure { fail(it) { onSelection(r, action, after) }; return@work }
            val (codes, lines) = res.getOrThrow()
            setSelectionActions()
            status((if (cloud && ocr && !fromScreen) "Google Cloud Vision" else "On-device") + " · ${SystemClock.elapsedRealtime() - t0} ms" +
                (if (appHit != null) " · the apps' own text" else if (fromScreen) " · from the screen read" else "") + " · ${Formatter.formatShortFileSize(this, Net.sent.get() - sent0)} sent")
            if (codes.isNotEmpty()) { showCodes(codes, false); codeChips.add(codes, a) }
            if (lines != null && lines.isNotEmpty()) {
                selText = LocalOcr.rows(lines).joinToString("\n") { r -> r.joinToString("   ") { it.text } }; a.text = selText
                setSelectionActions()
                section("Text"); textCard(selText!!)
                entityChips(selText!!)
            } else if (lines == null && wantText && codes.isEmpty()) {
                if (online && !CloudOcr.ready) onlineSetupHint("Online text recognition needs a Google Cloud API key with the Vision API enabled.")
                else downloadPrompt(LocalOcr.missing(), "Recognize text on device") { onSelection(r, action) }
            }
            if (lines != null && !cloud && LocalOcr.mostlyUnreadable) scriptHint()
            else if (codes.isEmpty() && lines.isNullOrEmpty() && lines != null) { reject(); note("No text or codes in the selection. Search the image instead?") }
            if (action == "translate") selText?.let { translateText(it) }
            // Answered from the apps' own text: when the screen read ends and finds more in the
            // selection (text in a picture), answer again with it.
            if (appHit != null) screenRead?.thenAccept { all ->
                if (inside(all, full, rect).size > appHit.size) App.ui { if (g == gen && !isDestroyed && selRect == rect) onSelection(r, action) }
            }
            after?.invoke()
        }
    }

    /**
     * A tap. The square is already on screen; on a worker thread this narrows it to the image
     * region, the object under the finger or an edge-defined region. The square's action starts
     * after 140 ms if inference is still busy, and the panel is updated again when the box
     * arrives, so a slow phone still reacts at once.
     */
    private fun smartSelection(square: RectF, tapX: Float, tapY: Float) {
        val my = ++smartGen
        val add = adding; adding = false; lens.addMode = false
        if (!Prefs.smartSelect) { newSelection(square, add = add); return }
        val f = frame ?: return
        val frameArea = f.width.toFloat() * f.height
        // Pictures from this overlay's own capture only; a read that has not arrived yet gives none.
        // A picture covering most of the screen is a window or a container, not the object tapped.
        val region = appRead?.getNow(null)?.imageAt(tapX, tapY)
            ?.takeIf { TapTarget.isPicture(it.width(), it.height(), f.width, f.height) }
        fun show(r: RectF) { if (r != square) lens.refineSelection(r) }
        fun prompt() {
            if (!SmartSelect.ready)
                downloadPrompt(SmartSelect.missing(), "Select objects on tap · PP-PicoDet (Apache-2.0)") { }
        }
        var placed = false
        // The square is answered at once and replaced when the object box arrives: one area, re-run.
        fun deliver(r: RectF, after: (() -> Unit)? = null) {
            if (placed) editSelection(r) else newSelection(r, after, add)
            placed = true
        }
        if (!SmartSelect.ready) {
            // Without the model the accessibility picture and the straight-edge rectangle still
            // work; the detector is offered after this selection has been answered.
            val base = region?.let { RectF(it) } ?: square
            show(base)
            if (region != null) { deliver(base) { prompt() }; return }
            bg {
                val box = runCatching {
                    val side = minOf(800, f.width, f.height)
                    val left = (tapX - side / 2f).toInt().coerceIn(0, f.width - side)
                    val top = (tapY - side / 2f).toInt().coerceIn(0, f.height - side)
                    val crop = pixelsFast(Rect(left, top, left + side, top + side))
                    org.quesel.core.vision.RegionFinder.find(crop, tapX - left, tapY - top)
                        ?.let { RectF(it.left + left, it.top + top, it.right + left, it.bottom + top) }
                }.getOrNull()
                App.ui {
                    if (my != smartGen || isDestroyed || lens.selection != square) return@ui
                    val r = box ?: square
                    show(r)
                    deliver(r) { prompt() }
                }
            }
            return
        }
        // A small picture or icon is exactly the object; no need to spend a model run on it.
        if (region != null && region.width() * region.height() < frameArea * 0.06f) {
            val r = RectF(region); show(r); deliver(r); return
        }
        // A local action may start on the square and run again on the refined box; an upload may
        // not (it would send the screen twice), so it waits for the box, up to 1.5 s.
        val uploads = Prefs.afterSelect == "image" || (online && CloudOcr.ready && Net.allowed(Net.OCR)) ||
            (Prefs.afterSelect == "translate" && translationMayUpload())
        var started = false
        val timeout = Runnable {
            if (my == smartGen && !isDestroyed && lens.selection == square) { started = true; deliver(square) }
        }
        App.main.postDelayed(timeout, if (uploads) 1500 else 140)
        bg {
            val result = runCatching {
                val side = minOf(800, f.width, f.height)
                val left = (tapX - side / 2f).toInt().coerceIn(0, f.width - side)
                val top = (tapY - side / 2f).toInt().coerceIn(0, f.height - side)
                val crop = pixelsFast(Rect(left, top, left + side, top + side))
                val box = SmartSelect.select(crop, tapX - left, tapY - top,
                    region?.let { RectF(it.left - left, it.top - top, it.right - left, it.bottom - top) })
                val mapped = region?.let { RectF(it) }
                when {
                    // The detector found nothing smaller than the picture: the whole picture is the object.
                    mapped != null && (box == null || box.width * box.height >= mapped.width() * mapped.height() * 0.92f) -> mapped
                    box != null -> RectF(box.left + left, box.top + top, box.right + left, box.bottom + top)
                    else -> null
                }
            }.getOrNull()
            App.ui {
                if (my != smartGen || isDestroyed) return@ui
                App.main.removeCallbacks(timeout)
                if (result != null && lens.selection == square && !(started && uploads)) {
                    lens.refineSelection(result)
                    deliver(result)
                } else if (!started && lens.selection == square) deliver(square)
            }
        }
    }

    /** Like [withPixels], but crops straight from the frame when the full-screen cache does not exist yet. */
    private fun pixelsFast(r: Rect): ArgbImage {
        val cached = synchronized(pixelLock) { pixelCache?.also { pixelUsers++ } }
        if (cached == null) return (frame ?: throw IllegalStateException("no frame")).argb(r)
        try {
            val out = IntArray(r.width() * r.height())
            for (y in 0 until r.height()) System.arraycopy(cached.pixels, (r.top + y) * cached.width + r.left, out, y * r.width(), r.width())
            return ArgbImage(r.width(), r.height(), out)
        } finally { synchronized(pixelLock) { pixelUsers--; dropPixelsIfIdle() } }
    }

    /**
     * [lines] read from [area] (a region of the frame) cut to what the selection border [sel]
     * shows: lines at least 60 % inside it vertically, cut to the characters inside it.
     */
    private fun inside(lines: List<TextLine>, area: Rect, sel: Rect): List<TextLine> = lines.mapNotNull { l ->
        val b = l.quad.bounds(); val top = b[1] + area.top; val bottom = b[3] + area.top
        val overlap = minOf(bottom, sel.bottom.toFloat()) - maxOf(top, sel.top.toFloat())
        if (overlap < 0.6f * (bottom - top)) null
        else clipChars(l, b[0] + area.left, b[2] - b[0], sel.left.toFloat(), sel.right.toFloat())
    }

    private fun setSelectionActions() {
        val many = areas.size > 1
        val t = selText
        val list = ArrayList<Triple<String, Int, () -> Unit>>()
        for (id in SelectionActions.order()) when (id) {
            "image" -> list += Triple(if (many) "Search all areas" else "Search image", R.drawable.ic_image_search) {
                if (many) searchImage(null, all = true) else searchImage(selRect)
            }
            "chat" -> list += Triple(if (many) "Chat about all areas" else "AI chat", R.drawable.ic_chat) { chat() }
            "copy" -> if (t != null) list += Triple("Copy text", R.drawable.ic_copy) { copy(t) }
            "read" -> if (t == null) list += Triple("Read text", R.drawable.ic_ocr) { selRectF?.let { onSelection(it, "text") } }
            "translate" -> list += Triple("Translate", R.drawable.ic_translate) {
                if (t != null) translateText(t) else selRectF?.let { onSelection(it, "translate") }
            }
            "search_text" -> if (t != null) list += Triple("Search text", R.drawable.ic_search) { textSearch(t) }
            "save" -> list += Triple("Save", R.drawable.ic_save) { saveImage(selRect) }
            "share" -> list += Triple("Share", R.drawable.ic_share) { shareImage(selRect) }
        }
        setActions(*list.toTypedArray())
        val region = selRectF ?: return
        selectionMenu.show(
            lens.mapToView(region),
            listOf(
                SelectionMenu.Item("Pin", R.drawable.ic_pin) { pinSelection(region) },
                SelectionMenu.Item("Select more", R.drawable.ic_layers, enabled = areas.canAdd) { startAdd() },
            ),
        )
    }

    /** Keeps a small copy of the cropped selection above other apps through the accessibility service. */
    private fun pinSelection(region: RectF) {
        val f = frame ?: return
        val left = region.left.toInt().coerceIn(0, f.width - 1)
        val top = region.top.toInt().coerceIn(0, f.height - 1)
        val right = region.right.toInt().coerceIn(left + 1, f.width)
        val bottom = region.bottom.toInt().coerceIn(top + 1, f.height)
        // The frame is in screenshot pixels; the pin window wants screen pixels. The lens may be
        // letterboxed and the canvas host is translated up while the results panel is open.
        val view = lens.mapToView(region)
        val loc = IntArray(2)
        lens.getLocationOnScreen(loc)
        val screenX = (loc[0] + view.left).toInt()
        val screenY = (loc[1] + view.top).toInt()
        val revealRect = RectF(loc[0] + view.left, loc[1] + view.top, loc[0] + view.right, loc[1] + view.bottom)
        val screen = windowManager.currentWindowMetrics.bounds
        // PinWindow shows a new pin at 55 % × 50 % of the screen; storing a larger copy only
        // wastes process memory, since the window draws it down at that size.
        val maxW = (screen.width() * 0.55f).toInt().coerceAtLeast(1)
        val maxH = (screen.height() * 0.5f).toInt().coerceAtLeast(1)
        bg {
            val pinned = scaledCrop(f, Rect(left, top, right, bottom), maxW, maxH)
            App.ui {
                if (isDestroyed) { pinned.recycle(); return@ui }
                if (!Pins.add(pinned, screenX, screenY, revealRect)) {
                    pinned.recycle()
                    toast(if (Pins.full) "You can pin up to ${Pins.MAX} images" else "Turn on the Quesel accessibility service to pin")
                } else toast("Pinned")
            }
        }
    }

    private var textBar: ActionMode? = null

    /**
     * Selected words get the system's floating text-selection bar (Copy, Share, Select all…) above
     * them, like text in any app; the handles under the selection change it. Links, numbers and
     * addresses in the selection add an item that opens them.
     */
    private fun showTextBar(t: String) {
        if (t.isBlank()) return
        selText = t
        textBar?.let {
            it.invalidate(); it.invalidateContentRect(); it.hide(0)
            EntityFinder.prefetch(t) { textBar?.invalidate() }
            return
        }
        val bar = lens.startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(m: ActionMode, menu: Menu) = true
            override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean {
                val text = selText.orEmpty()
                menu.clear()
                fun add(id: Int, title: CharSequence) = menu.add(Menu.NONE, id, id, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                EntityFinder.find(text).firstOrNull()?.let { add(0, it.label) }
                add(1, getString(android.R.string.copy))
                add(2, "Search")
                add(3, "Translate")
                add(4, "Share")
                add(5, getString(android.R.string.selectAll))
                return true
            }
            override fun onActionItemClicked(m: ActionMode, item: MenuItem): Boolean {
                val text = selText ?: return false
                when (item.itemId) {
                    0 -> EntityFinder.find(text).firstOrNull()?.let { entityAction(it) }
                    1 -> copy(text)
                    2 -> textSearch(text)
                    3 -> { results.removeAllViews(); translateText(text); raise() }
                    4 -> shareText(text)
                    5 -> { lens.selectAllText(); return true }
                }
                m.finish(); return true
            }
            override fun onDestroyActionMode(m: ActionMode) { if (textBar === m) textBar = null; lens.clearTextSelection() }
            override fun onGetContentRect(m: ActionMode, v: View, out: Rect) {
                lens.textSelectionBounds()?.let { lens.mapToView(it).roundOut(out) }
            }
        }, ActionMode.TYPE_FLOATING)
        textBar = bar
        // The classifier finds dates and addresses off the main thread; re-prepare the bar when it has.
        EntityFinder.prefetch(t) { textBar?.invalidate() }
    }

    /** [img] at half size, each pixel the average of a 2×2 block. */
    private fun half(img: ArgbImage): ArgbImage {
        val w = img.width / 2; val h = img.height / 2; val src = img.pixels; val out = IntArray(w * h)
        for (y in 0 until h) {
            val r0 = 2 * y * img.width; val r1 = r0 + img.width
            for (x in 0 until w) {
                val a = src[r0 + 2 * x]; val b = src[r0 + 2 * x + 1]; val c = src[r1 + 2 * x]; val d = src[r1 + 2 * x + 1]
                fun ch(sh: Int) = (((a shr sh) and 255) + ((b shr sh) and 255) + ((c shr sh) and 255) + ((d shr sh) and 255)) / 4
                out[y * w + x] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }
        return ArgbImage(w, h, out)
    }

    private fun scanScreenCodes() {
        val f = frame ?: return
        runEager {
            withPixels { full ->
                // Downscale for speed: most codes on a phone screen are large enough at half resolution.
                // The full-resolution multi-format pass (~0.3 s) then runs only when the half-size
                // pass found nothing but a QR-shaped structure is there; its own finder-pattern
                // pass is cheap, and no QR that pass would decode can be rejected by it first.
                val codes = if (maxOf(f.width, f.height) <= 1400) Qr.scan(full, 1f, thorough = false) else {
                    val halfCodes = Qr.scan(half(full), 2f, thorough = false)
                    if (halfCodes.isNotEmpty()) halfCodes
                    else if (Qr.qrLike(full)) Qr.scan(full, 1f, thorough = false)
                    else emptyList()
                }
                Shot.mark("qr scanned")
                App.ui {
                    if (isDestroyed || codes.isEmpty()) return@ui
                    // Found by the automatic scan: outlined on screen with a small preview under each.
                    codeChips.setAuto(codes)
                }
            }
        }
    }

    /** The area a history thumbnail should show: the selection, or the selected words in Text mode. */
    private fun selectionThumbRect(): Rect? {
        lens.textSelectionBounds()?.let { r ->
            val f = frame ?: return selRect
            return Rect(r.left.toInt().coerceIn(0, f.width - 1), r.top.toInt().coerceIn(0, f.height - 1),
                r.right.toInt().coerceIn(1, f.width), r.bottom.toInt().coerceIn(1, f.height))
        }
        return selRect
    }

    // ------------------------------------------------------------------ online actions (explicit)
    internal fun selectionJpeg(rect: Rect?, rects: List<Rect> = listOfNotNull(rect)): ByteArray {
        if (rects.size > 1) return withPixels { MultiSearch.jpeg(it, rects) }
        val f = frame ?: throw IllegalStateException("no frame")
        val r = rects.firstOrNull() ?: Rect(0, 0, f.width, f.height)
        val scaled = scaledCrop(f, r, Prefs.imageMaxSide)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, Prefs.imageQuality.coerceIn(40, 95), out) // fresh encode: no EXIF/metadata
        scaled.recycle()
        return out.toByteArray()
    }

    /**
     * Uploads the selection (or every selected area when [all]) to [engine] and shows that
     * provider's results in the panel; [q] refines the image search with words where the provider
     * supports it.
     */
    private fun searchImage(
        rect: Rect?, engine: String = Prefs.imageEngine, q: String = "", picked: Boolean = false, all: Boolean = false,
    ) {
        val rects = if (all) areas.areas.map { Rect(it.rect) } else listOfNotNull(rect)
        val many = rects.size > 1
        val owner = if (rect != null || all) areas.current else null
        if (!Net.allowed(Net.IMAGE)) { fail(BlockedException("Image search is disabled in settings")) {}; return }
        val engines = Engines.imageOrder.filter { it != "custom" || Prefs.imageCustomUrl.isNotBlank() }
        showWeb("image", engines.map { it to Engines.IMAGE_NAMES.getValue(it) }, engine) { e -> searchImage(rect, e, q, picked = true, all = all) }
        Web.cookies("https://lens.google.com") // loads the WebView cookie store on the UI thread
        // An engine that is not set up must fail, not hand the image to the next provider.
        if (engine !in engines) {
            val name = Engines.IMAGE_NAMES[engine] ?: engine
            webError(IllegalStateException(if (engine == "custom") "The custom image search endpoint is not set"
                else "$name is not an available image search provider")) {}
            return
        }
        // Only the next provider, only when the user left the provider to the settings and asked
        // for a fallback. A provider picked from the chips is never extended.
        val fallback = if (!picked && Prefs.imageFallbackOn) ProviderOrder.next(engines, engine) else null
        val tried = listOfNotNull(engine, fallback)
        var consentEngine: String? = null
        val what = if (many) "${rects.size} areas" else "the selection"
        workGuarded(if (q.isBlank()) "Uploading $what to ${Engines.IMAGE_NAMES[engine]}…" else "Searching ${Engines.IMAGE_NAMES[engine]} for $what + “${q.take(40)}”…", { isCurrent ->
            if (!isCurrent()) throw CancellationException("image search superseded")
            val jpeg = if (all) selectionJpeg(null, rects) else selectionJpeg(rect)
            var last: Exception? = null
            for (e in tried) {
                if (!isCurrent()) throw CancellationException("image search superseded")
                try { return@workGuarded Triple(e, Engines.reverseImage(e, jpeg, Web::cookies, Web::storeCookies), jpeg.size) }
                catch (x: ConsentNeeded) { consentEngine = e; throw x }
                catch (x: BlockedException) { throw x } catch (x: Exception) { last = x }
            }
            throw last ?: IllegalStateException("No image search engine enabled")
        }, watch = if (all) areas.areas.toList() else listOfNotNull(owner)) { r ->
            r.onSuccess { (e, url, size) ->
                selectProvider(e)
                // A combined search has no single thumbnail; the text names the area count instead.
                val thumb = rects.singleOrNull()
                HistoryStore.record(source,
                    if (q.isBlank()) HistoryKind.IMAGE else HistoryKind.IMAGE_TEXT, e,
                    if (many && q.isBlank()) "${rects.size} areas" else q,
                    url = Engines.withQuery(e, url, q), frame = if (thumb != null) frame else null, rect = thumb)
                toast("${Engines.IMAGE_NAMES[e]} · ${Formatter.formatShortFileSize(this, size.toLong())} sent" +
                    if (q.isNotBlank() && !Engines.takesQuery(e)) " · ${Engines.IMAGE_NAMES[e]} cannot add words" else "")
                if (Prefs.resultsInBrowser) { closeWeb(); browserTab(Engines.withQuery(e, url, q)) }
                else {
                    // The pick closure reads the current areas when it is tapped, so resized or
                    // removed areas upload their current regions rather than the ones at page creation.
                    val page = SelectionAreas.Page(SelectionAreas.PageKind.IMAGE, engines.map { it to Engines.IMAGE_NAMES.getValue(it) }, e, Engines.withQuery(e, url, q)) { x ->
                        if (many) searchImage(null, x, q, picked = true, all = true)
                        else owner?.let { searchImage(it.rect, x, q, picked = true) }
                    }
                    owner?.panel?.page = page; loadWeb(page.url)
                }
            }.onFailure { err ->
                if (err is ConsentNeeded) {
                    // Show the provider's consent page; once the user has answered it and the page
                    // moves on, upload again to the same provider with the choice they made.
                    afterConsent = { searchImage(rect, consentEngine ?: engine, q, picked = true, all = all) }
                    loadWeb(err.url)
                } else webError(err) { searchImage(rect, engine, q, picked, all) }
            }
        }
    }

    private fun textSearch(q: String, engine: String = Prefs.textEngine) {
        if (q.isBlank()) return
        if (Prefs.textInApp && Prefs.searxUrl.isNotEmpty()) {
            work("Searching…", { Engines.searxResults(q) }, watch = listOfNotNull(areas.current)) { r ->
                r.onSuccess { list ->
                    val thumb = selectionThumbRect()
                    HistoryStore.record(source, HistoryKind.TEXT, "searxng", q, Engines.textSearchUrl(q, "searxng"),
                        frame = if (thumb != null) frame else null, rect = thumb)
                    results.removeAllViews(); section("Results for “${q.take(60)}”")
                    if (list.isEmpty()) note("No results.")
                    list.forEach { webResult(it) }
                    panel(if (Prefs.resultsFull) BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_HALF_EXPANDED)
                }.onFailure { fail(it) { textSearch(q) } }
            }
            return
        }
        if (!Net.allowed(Net.SEARCH)) { fail(BlockedException("Web search is disabled in settings")) {}; return }
        val engines = buildList {
            addAll(listOf("duckduckgo" to "DuckDuckGo", "google" to "Google", "bing" to "Bing", "startpage" to "Startpage", "brave" to "Brave"))
            if (Prefs.searxUrl.isNotEmpty()) add("searxng" to "SearXNG")
            if (Prefs.textCustomUrl.isNotEmpty()) add("custom" to "Custom")
            if (none { it.first == engine }) add(0, engine to engine.replaceFirstChar { it.uppercase() })
        }
        val thumb = selectionThumbRect()
        HistoryStore.record(source, HistoryKind.TEXT, engine, q, Engines.textSearchUrl(q, engine),
            frame = if (thumb != null) frame else null, rect = thumb)
        if (Prefs.resultsInBrowser) { browserTab(Engines.textSearchUrl(q, engine)); return }
        showWeb("text", engines, engine) { e -> textSearch(q, e) }
        val page = Engines.textSearchUrl(q, engine)
        areas.current?.panel?.page = SelectionAreas.Page(SelectionAreas.PageKind.TEXT, engines, engine, page) { e -> textSearch(q, e) }; loadWeb(page)
    }

    /** A result page in the default browser (Custom Tab), at the panel's half height where supported. */
    private fun browserTab(url: String) {
        val h = if (Prefs.resultsFull) 0 else (resources.displayMetrics.heightPixels * 0.6f).toInt()
        if (!Web.customTab(this, url, h)) toast("No browser to open the page")
    }

    // ------------------------------------------------------------------ in-app result panel
    /** Opens the result panel with a provider switcher; [onPick] runs when another provider is chosen. */
    private fun showWeb(kind: String, providers: List<Pair<String, String>>, current: String, onPick: (String) -> Unit) {
        ensureSheet()
        webKind = kind
        showProviders(providers, current, onPick)
        findViewById<View>(R.id.web_browser).visibility = View.VISIBLE
        findViewById<View>(R.id.scroll).visibility = View.GONE
        findViewById<View>(R.id.actions).parent.let { (it as View).visibility = View.GONE }
        val host = findViewById<ViewGroup>(R.id.web_host)
        host.visibility = View.VISIBLE
        if (web == null) web = Web.create(this, feature = { when (webKind) { null -> null; "image" -> Net.IMAGE; "translate" -> Net.TRANSLATE; "chat" -> Net.AI; else -> Net.SEARCH } },
            onExternal = { open(it.toString()) }, onLoaded = { url -> chatFill?.onLoaded(url) },
            pageColor = { if (Prefs.pageTheme) MaterialColors.getColor(sheetView, com.google.android.material.R.attr.colorSurfaceContainerLow) else null }, onPage = { url ->
            val host = url?.let { Uri.parse(it).host }
            if (afterConsent != null && host != null && !host.startsWith("consent.")) {
                val next = afterConsent; afterConsent = null
                web?.stopLoading(); next?.invoke()
            }
        }).also {
            host.addView(it, ViewGroup.LayoutParams(-1, -1))
        }
        web?.stopLoading()
        // Half height by default, like the system's own lens: pull the header up for more, down to close.
        panel(if (Prefs.resultsFull) BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_HALF_EXPANDED)
        fitWeb()
    }

    private var providerRow: ((String) -> Unit)? = null

    /** Shows a provider row; the caller decides whether a page or a result card sits under it. */
    private fun showProviders(providers: List<Pair<String, String>>, current: String, onPick: (String) -> Unit) {
        providerRow = { cur -> options(findViewById(R.id.providers), providers.map { (id, name) -> Opt.Toggle(name, null, id == cur) { if (id != cur) onPick(id) } }) }
        providerRow?.invoke(current)
        findViewById<View>(R.id.web_bar).visibility = View.VISIBLE
    }

    /** Marks [id] as the provider shown (a fallback may have answered instead of the one tapped). */
    private fun selectProvider(id: String) { providerRow?.invoke(id) }

    private fun loadWeb(url: String) {
        if (webKind == null) return
        // Search URLs can come from settings (SearXNG, custom templates): never javascript: or
        // plain HTTP to the Internet.
        if (!org.quesel.net.Net.isAllowedPageUrl(url)) { webError(java.io.IOException("Only HTTPS addresses can be opened: $url")) {}; return }
        web?.loadUrl(url)
    }

    private fun webError(e: Throwable, retry: () -> Unit) {
        web?.loadDataWithBaseURL(null, "<html><body style='font:16px sans-serif;padding:16px;color:#555'>" +
            android.text.Html.escapeHtml(e.message ?: e.javaClass.simpleName) + "<br><br>Pick another provider above, or go back.</body></html>",
            "text/html", "utf-8", null)
        if (e is BlockedException || e is NeedsModelException) { closeWeb(); fail(e, retry) }
    }

    /** Closes the result page. [settled]: the panel state the user dragged it to (kept). */
    private fun closeWeb(settled: Int? = null, quiet: Boolean = false) {
        if (webKind == null) return
        if (!quiet) areas.current?.panel?.page = null
        webKind = null; afterConsent = null; gen++; busy(false, null)
        chatFill?.cancel(); chatFill = null
        web?.apply { stopLoading(); loadUrl("about:blank"); clearHistory() }
        findViewById<View>(R.id.web_bar).visibility = View.GONE
        findViewById<View>(R.id.web_host).visibility = View.GONE
        findViewById<View>(R.id.scroll).visibility = View.VISIBLE
        findViewById<View>(R.id.actions).parent.let { (it as View).visibility = View.VISIBLE }
        sheet.isDraggable = true
        fitWeb()
        if (quiet) return
        // A whole-screen search goes back to selecting; a selection's search back to its actions.
        if (selRect == null && lens.mode == LensView.Mode.SELECT) { if (settled != BottomSheetBehavior.STATE_HIDDEN) showIdle(); return }
        // The upload note replaced what was shown: bring back the selection's text, if any.
        results.removeAllViews()
        selText?.let { section("Text"); textCard(it); entityChips(it) } ?: note("Choose what to do with the selection.")
        if (settled == null) panel(BottomSheetBehavior.STATE_HALF_EXPANDED)
    }

    private fun submitQuery() {
        val q = query.text?.toString()?.trim().orEmpty()
        (getSystemService(InputMethodManager::class.java)).hideSoftInputFromWindow(query.windowToken, 0)
        // The search field searches the web; AI actions take the selection from their own chips.
        // A region and words: search by the image, refined with the words (like the system lens).
        if (selRect != null && q.isNotEmpty() && Net.allowed(Net.IMAGE)) searchImage(selRect, q = q)
        else if (q.isNotEmpty()) textSearch(listOfNotNull(selText?.take(200)?.takeIf { selRect != null }, q).joinToString(" "))
        else selText?.takeIf { selRect != null && it.isNotBlank() }?.let { textSearch(it.take(200)) }
    }

    /** Opens the first provider in the AI chat order, or [id] when one was picked in the panel. */
    private fun chat(id: String? = null, whole: Boolean? = null) {
        ensureSheet()
        // A provider picked in the panel, or a retry, keeps what the first request sent.
        val all = whole ?: (id != null && chatWhole)
        chatWhole = all
        val rects = if (all) listOfNotNull(frame?.let { Rect(0, 0, it.width, it.height) })
            else if (areas.size > 1) areas.areas.map { Rect(it.rect) } else listOfNotNull(selRect)
        if (rects.isEmpty()) return
        val watch = if (rects.size > 1) areas.areas.toList() else listOfNotNull(areas.current)
        if (!Net.allowed(Net.AI)) { fail(BlockedException("AI is disabled in settings")) {}; return }
        val target = id ?: ChatProviders.first()
        val endpoint = ChatProviders.endpoint(target)
        val q = query.text?.toString()?.trim().orEmpty().ifBlank { Prefs.chatPrompt }
        if (endpoint != null) {
            unloadChatPage()
            aiChat.open(endpoint, rects, q, watch)
            return
        }
        // A stale id (its endpoint was deleted) must not be handed to ChatSites.site(), whose
        // fallback is Duck.ai: the wrong provider would get the selection.
        if (ChatSites.ALL.none { it.id == target }) {
            closeWeb(quiet = true)
            results.removeAllViews()
            card("This AI provider is no longer set up", "Settings") { openSettings() }
            raise()
            return
        }
        chatSite(target, rects, q, watch)
    }

    /** Stops a web chat page's hand-over script from sending after the user switched away. */
    private fun unloadChatPage() {
        chatFill?.cancel(); chatFill = null
        web?.apply { stopLoading(); loadUrl("about:blank"); clearHistory() }
    }

    /** The hand-over to the AI chat page shown in the panel, until it has sent or given up. */
    private var chatFill: ChatSites.Fill? = null
    /** The current AI chat was asked about the whole screen (the screen button), not a selection. */
    private var chatWhole = false

    /** Opens an AI chat site in the panel and gives it the selected areas and the question there. */
    private fun chatSite(id: String, rects: List<Rect>, q: String, watch: List<SelectionAreas.Area>) {
        val site = ChatSites.site(id)
        val separate = site.manyImages && rects.size > 1
        val prompt = when {
            separate -> "These ${rects.size} images are separate selected areas of the same screen. $q"
            rects.size > 1 -> "This image combines ${rects.size} separate selected areas of the same screen. $q"
            else -> q
        }
        val keepWhole = chatWhole
        val pagePick = { next: String -> chat(next, if (keepWhole) true else null) }
        chatFill?.cancel(); chatFill = null
        showWeb("chat", ChatProviders.pairs(), site.id) { chat(it) }
        // The chat belongs to this area: switching away and back reopens its page and provider row.
        areas.current?.panel?.page = SelectionAreas.Page(SelectionAreas.PageKind.CHAT, ChatProviders.pairs(), site.id, site.url, pagePick)
        panel(BottomSheetBehavior.STATE_EXPANDED)
        workGuarded("Opening ${site.name}…", { isCurrent ->
            val jpegs = if (separate) rects.map { selectionJpeg(it) } else listOf(selectionJpeg(null, rects))
            if (!isCurrent()) throw CancellationException("chat superseded")
            jpegs
        }, watch = watch) { r ->
            r.onSuccess { jpegs ->
                val w = web ?: return@onSuccess
                chatFill = ChatSites.Fill(w, site, ChatSites.script(site, jpegs, prompt)) { state ->
                    if (state != "sent") { toast(ChatSites.problem(state, site)); return@Fill }
                    // Keep the conversation's address (when the page moved) for a return to the area.
                    areas.current?.panel?.page = SelectionAreas.Page(SelectionAreas.PageKind.CHAT, ChatProviders.pairs(), site.id, w.url ?: site.url, pagePick)
                    recordAiChat(site.name, prompt, rects)
                }
                loadWeb(site.url)
            }.onFailure { e -> webError(e) { chat(id) } }
        }
    }

    /** Puts the AI chat provider row above the result card; there is no page under it. */
    internal fun chatPanel(current: String, providers: List<Pair<String, String>>, pick: (String) -> Unit) {
        ensureSheet()
        webKind = "chat"
        areas.current?.panel?.page = SelectionAreas.Page(SelectionAreas.PageKind.CHAT, providers, current, "") { pick(it) }
        showProviders(providers, current, pick)
        findViewById<View>(R.id.web_browser).visibility = View.GONE
        findViewById<View>(R.id.web_host).visibility = View.GONE
        findViewById<View>(R.id.scroll).visibility = View.VISIBLE
        findViewById<View>(R.id.actions).parent.let { (it as View).visibility = View.GONE }
        panel(BottomSheetBehavior.STATE_EXPANDED)
        fitWeb()
    }

    /** A whole-screen chat keeps no thumbnail: the setting promises one of the selected area only. */
    private fun recordAiChat(provider: String, prompt: String, rects: List<Rect>) {
        HistoryStore.record(source, HistoryKind.AI, provider, prompt,
            frame = if (!chatWhole && rects.size == 1) frame else null, rect = if (chatWhole) null else rects.singleOrNull())
    }

    private fun translateText(t: String, engine: String? = null) {
        engineOverride = engine
        translateEngine = engine ?: runCatching { sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        val sent0 = Net.sent.get()
        work("Translating…", { Translation.translate(listOf(t), engine = engine ?: sourceTranslator(), source = translateSource) },
            watch = listOfNotNull(areas.current)) { r ->
            r.onSuccess { out ->
                if (out.engine != "none") {
                    val thumb = selectionThumbRect()
                    HistoryStore.record(source, HistoryKind.TRANSLATE, out.engine, out.texts[0],
                        from = out.source.orEmpty(), to = Prefs.targetLang,
                        frame = if (thumb != null) frame else null, rect = thumb)
                }
                results.removeAllViews()
                section("Translation" + (out.source?.let { " from ${Locale(it).displayLanguage}" } ?: ""))
                status("${Engines.TRANSLATOR_NAMES[out.engine] ?: out.engine} · ${Formatter.formatShortFileSize(this, Net.sent.get() - sent0)} sent")
                textCard(out.texts[0])
                translatorChips(out.engine, { e -> translateText(t, e) }, "Google Translate (web)") { translateWeb(t) }
            }.onFailure { fail(it) { translateText(t, engine) } }
            if (r.isFailure) translatorChips(engine, { e -> translateText(t, e) }, "Google Translate (web)") { translateWeb(t) }
        }
    }

    /** "Translate with" chips: every translator that is set up, plus one keyless web option. */
    private fun translatorChips(current: String?, pick: (String) -> Unit, webLabel: String, web: () -> Unit) {
        val group = ChipGroup(this).apply { layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) } }
        val ready = Engines.TRANSLATORS.filter { Engines.translatorReady(it) }
        val items = ready.mapTo(ArrayList<Opt>(ready.size + 1)) { e -> Opt.Toggle(Engines.TRANSLATOR_NAMES.getValue(e), null, e == current) { if (e != current) pick(e) } }
        items += Opt.Action(webLabel, R.drawable.ic_open, web)
        if (ready.size == 1) items += Opt.Action("Set up DeepL, Google or Microsoft…") { openSettings() }
        options(group, items)
        section("Translate with"); results.addView(group)
    }

    private fun translateWeb(t: String) {
        if (!Net.allowed(Net.TRANSLATE)) { fail(BlockedException("Online translation is disabled in settings")) {}; return }
        val url = Engines.translateWebUrl(t, Prefs.targetLang)
        val thumb = selectionThumbRect()
        HistoryStore.record(source, HistoryKind.TRANSLATE, "gt", t, url = url, to = Prefs.targetLang,
            frame = if (thumb != null) frame else null, rect = thumb)
        showWeb("translate", listOf("gt" to "Google Translate"), "gt") {}
        areas.current?.panel?.page = SelectionAreas.Page(SelectionAreas.PageKind.TRANSLATE, listOf("gt" to "Google Translate"), "gt", url) {}
        loadWeb(url)
    }

    // ------------------------------------------------------------------ small actions
    private fun open(url: String) {
        // Links can come from result pages and SearXNG answers: web addresses only.
        val scheme = Uri.parse(url).scheme?.lowercase()
        if (scheme != "https" && scheme != "http") { toast("Not a web address"); return }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast("No browser found") }
    }

    /** Opens a QR/barcode result and records it in the history. */
    internal fun openCode(c: Code, intent: Intent) {
        if (runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) return
        HistoryStore.record(source, HistoryKind.CODE, c.format.lowercase(Locale.US), c.text,
            url = intent.data?.toString().orEmpty(), frame = frame)
    }

    internal fun copy(t: String) {
        copySensitive(t)
        Haptics.tick(findViewById(R.id.root), HapticFeedbackConstants.CONFIRM)
        if (Build.VERSION.SDK_INT < 33) toast("Copied")
    }

    private fun shareText(t: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), null))
    }

    internal fun shareImage(rect: Rect?) {
        bg {
            val jpeg = runCatching { selectionJpeg(rect) }.getOrNull() ?: return@bg
            val uri = ShareProvider.offer(packageName, jpeg)
            App.ui {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
            }
        }
    }

    /**
     * Saves the selection (or the whole screen) at full resolution as PNG to Pictures/Quesel.
     * MediaStore insert of the app's own file: no storage permission needed.
     */
    internal fun saveImage(rect: Rect?) {
        val f = frame ?: return
        bg {
            val r = runCatching {
                val reg = rect ?: Rect(0, 0, f.width, f.height)
                val bmp = cropOf(f, reg)
                val name = "Quesel_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + ".png"
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/Quesel")
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
                val cr = contentResolver
                val uri = cr.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create the file")
                try {
                    val written = cr.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    check(written) { "Could not encode the image" }
                    val published = cr.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                    check(published == 1) { "Could not publish the file" }
                } catch (e: Exception) { cr.delete(uri, null, null); throw e } finally { bmp.recycle() }
                name
            }
            App.ui { if (!isDestroyed) toast(r.fold({ "Saved to Pictures/Quesel" }, { "Save failed: ${it.message}" })) }
        }
    }

    internal fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    /** Feedback for an action in the visible overlay; the toast stays for screens without a root. */
    internal fun snack(s: String) = Snackbar.make(findViewById(R.id.root), s, Snackbar.LENGTH_SHORT).show()

    /** "Nothing found": a short rejection tick, like the system's selection feedback. */
    private fun reject() = Haptics.tick(findViewById(R.id.root), HapticFeedbackConstants.REJECT)

    internal fun fail(e: Throwable, retry: () -> Unit) {
        reject()
        results.removeAllViews()
        when (e) {
            is NeedsModelException -> downloadPrompt(e.packIds, e.message ?: "Download needed", retry)
            is BlockedException -> card(e.message ?: "Blocked", "Settings") { openSettings() }
            else -> card(e.message ?: e.javaClass.simpleName, "Retry", retry)
        }
        raise()
    }

    // ------------------------------------------------------------------ view builders
    private fun setActions(vararg a: Triple<String, Int, () -> Unit>) =
        options(actions, a.map { (label, icon, fn) -> Opt.Action(label, icon, fn) })

    internal fun tv(text: CharSequence, style: Int, colorAttr: Int = com.google.android.material.R.attr.colorOnSurface) =
        TextView(this).apply {
            setTextAppearance(resolveStyle(style))
            setTextColor(MaterialColors.getColor(this, colorAttr)); this.text = text
        }

    private fun resolveStyle(attr: Int): Int {
        val tv = android.util.TypedValue(); theme.resolveAttribute(attr, tv, true); return tv.resourceId
    }

    internal fun section(title: String) = results.addView(tv(title, com.google.android.material.R.attr.textAppearanceTitleSmall,
        androidx.appcompat.R.attr.colorPrimary).apply { updatePadding(top = dp(16), bottom = dp(6)) })

    private fun note(text: String) = results.addView(tv(text, com.google.android.material.R.attr.textAppearanceBodyMedium,
        com.google.android.material.R.attr.colorOnSurfaceVariant).apply { updatePadding(top = dp(12)) })

    internal fun status(text: String) = results.addView(tv(text, com.google.android.material.R.attr.textAppearanceLabelSmall,
        com.google.android.material.R.attr.colorOnSurfaceVariant).apply { updatePadding(top = dp(8)) })

    /** Adds an inflated result card to the panel; helpers own their layout, this owns the panel. */
    internal fun addResult(v: View) { results.addView(v) }
    internal fun cardView(): Pair<MaterialCardView, LinearLayout> {
        val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(8)) }
        val card = MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewFilledStyle).apply {
            addView(inner); layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
        results.addView(card)
        return card to inner
    }

    internal fun button(label: String, icon: Int?, fn: () -> Unit) =
        MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = label; icon?.let { setIconResource(it) }; setOnClickListener { fn() }
        }

    /** A result card; [markdown] renders an AI answer's formatting (Copy still copies plain text). */
    internal fun textCard(text: String, markdown: Boolean = false, share: Boolean = false) {
        val (_, inner) = cardView()
        val shown = if (markdown) Markdown.render(this, text) else text
        inner.addView(tv(shown, com.google.android.material.R.attr.textAppearanceBodyLarge).apply { setTextIsSelectable(true); keepText() })
        inner.addView(LinearLayout(this).apply {
            gravity = Gravity.END
            addView(button("Copy", R.drawable.ic_copy) { copy(shown.toString()) })
            if (share) addView(button("Share", R.drawable.ic_share) { shareText(text) })
        })
    }

    internal fun card(text: String, action: String?, fn: (() -> Unit)?) {
        val (_, inner) = cardView()
        inner.addView(tv(text, com.google.android.material.R.attr.textAppearanceBodyMedium))
        if (action != null && fn != null) inner.addView(LinearLayout(this).apply { gravity = Gravity.END; addView(button(action, null, fn)) })
    }

    private fun entityChips(src: String) {
        // One chip group per area: restoring another area's views must not bring its chips along.
        val a = areas.current ?: return
        val group = a.panel.entityGroup ?: ChipGroup(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }.also { a.panel.entityGroup = it }
        (group.parent as? ViewGroup)?.removeView(group)
        renderEntityChips(group, EntityFinder.find(src))
        if (group.childCount > 0) results.addView(group)
        val g = gen
        EntityFinder.findAsync(src) { list ->
            if (isDestroyed || g != gen || lens.mode != LensView.Mode.SELECT || selText != src ||
                areas.current !== a) return@findAsync
            renderEntityChips(group, list)
            if (group.parent == null && group.childCount > 0) results.addView(group)
        }
    }

    private fun renderEntityChips(group: ChipGroup, list: List<EntityFinder.Action>) {
        group.removeAllViews()
        for (a in list) group.addView(Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
            text = a.label; setChipIconResource(R.drawable.ic_open); isChipIconVisible = true
            setOnClickListener { entityAction(a) }
        })
        if (group.childCount == 0 && group.parent != null) (group.parent as? ViewGroup)?.removeView(group)
    }

    /** Runs an entity action through the same paths the overlay uses for links, search and maps. */
    private fun entityAction(a: EntityFinder.Action) {
        val query = a.query
        if (query != null) { textSearch(query); return }
        runCatching { startActivity(a.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    internal fun showCodes(codes: List<Code>, replace: Boolean, open: Boolean = true) {
        if (replace) results.removeAllViews()
        for (c in codes) {
            section(c.format.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() })
            val (_, inner) = cardView()
            inner.addView(tv(c.text, com.google.android.material.R.attr.textAppearanceBodyLarge).apply { setTextIsSelectable(true); keepText() })
            inner.addView(LinearLayout(this).apply {
                gravity = Gravity.END
                EntityFinder.forCode(c.text).take(2).forEach { a -> addView(button(a.label, R.drawable.ic_open) {
                    openCode(c, a.intent) }) }
                addView(button("Copy", R.drawable.ic_copy) { copy(c.text) })
            })
        }
        if (open) raise()
    }

    private fun webResult(w: org.quesel.net.WebResult) {
        val (card, inner) = cardView()
        inner.addView(tv(w.title, com.google.android.material.R.attr.textAppearanceTitleSmall))
        inner.addView(tv(Uri.parse(w.url).host ?: w.url, com.google.android.material.R.attr.textAppearanceLabelSmall,
            androidx.appcompat.R.attr.colorPrimary))
        if (w.snippet.isNotBlank()) inner.addView(tv(w.snippet.take(220), com.google.android.material.R.attr.textAppearanceBodySmall,
            com.google.android.material.R.attr.colorOnSurfaceVariant).apply { updatePadding(bottom = dp(4)) })
        card.setOnClickListener { open(w.url) }
    }

    companion object {
        /** Screens this narrow (320 dp phones) get the compact floating bar labels. */
        private const val NARROW_DP = 340
        private const val HIDING = "hiding"
        /** Material 3 "emphasized decelerate" easing, for things entering the screen. */
        private val EMPHASIZED = android.view.animation.PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
        @Volatile var current: LensActivity? = null
            private set
        @Volatile var resumedNow = false
            private set
    }
}

/**
 * With "Use Android's text classifier" off, selecting text in this view must not hand it to the
 * platform classifier either (Android's smart selection asks it on every selection).
 */
internal fun <T : android.widget.TextView> T.keepText(): T = apply {
    if (!Prefs.textClassifier) setTextClassifier(android.view.textclassifier.TextClassifier.NO_OP)
}
