package org.quesel.ui.lens

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.textfield.TextInputEditText
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.capture.CaptureMode
import org.quesel.core.net.SelectionRetry
import org.quesel.core.settings.PullAction
import org.quesel.core.settings.ScreenAction
import org.quesel.ui.AiChat
import org.quesel.ui.AreaTabs
import org.quesel.ui.LensActivity
import org.quesel.ui.SettingsActivity
import org.quesel.ui.showMoreMenu
import org.quesel.ui.dp
import org.quesel.ui.DecelerateFallback
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration
import org.quesel.ui.motionEasing
import org.quesel.ui.keepText
import org.quesel.ui.options

/**
 * The overlay's own chrome: the lazily inflated panel, the resting panel content, the opening
 * and closing animations, and the settings hand-off. It holds no state of its own.
 */
class ChromeController(private val activity: LensActivity) {
    private val modesCtl = ModeController(activity)
    internal val keyboardLift = KeyboardLift(activity)

    /**
     * Inflates the panel's content on first use. With the "floating bar" style (the default) a
     * plain open never shows the panel, so its ~40 views (and the TextInputLayout's theme work)
     * are not paid for until the user selects something or opens the search field.
     */
    fun ensureSheet() {
        if (activity.sheetReady) return
        activity.sheetReady = true
        activity.findViewById<android.view.ViewStub>(R.id.sheet_stub)?.inflate()
        activity.sheetContent = activity.findViewById(R.id.sheet_content); activity.dataUse.attach(activity.findViewById(R.id.data_use))
        activity.setResults(activity.findViewById(R.id.results), activity.findViewById(R.id.actions),
            activity.findViewById(R.id.progress), activity.findViewById<TextInputEditText>(R.id.query).keepText())
        // The top-right language chip steps aside while the panel shows its own source/target selector.
        activity.results.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> activity.applyLanguage() }
        activity.areaBar = activity.findViewById(R.id.area_bar)
        activity.areaTabs = AreaTabs(activity.findViewById(R.id.area_tabs)) { g, items -> g.options(activity, items) }
        activity.selection.syncAreaSections()
        activity.aiChat = AiChat(activity.renderer, { c, p, pick -> activity.panel.cardPanel(ResultKind.CHAT, c, p, pick) }, { id -> activity.chatActions.chat(id) },
            { l, t, w, d -> activity.workGuarded(l, t, w, d) }, { rect -> activity.frames.selectionJpeg(rect) },
            activity.chatActions::recordAiChat, activity.share::fail,
            { activity.areas.selected }, { activity.frames.frame?.let { android.graphics.Rect(0, 0, it.width, it.height) } })
        animateChildren(activity.results); if (Prefs.compactOptions) animateChildren(activity.actionTiles) // tiles bring their own
        activity.sheetContent.updatePadding(bottom = activity.bottomInset)
        // The collapsed height follows the rows above the progress bar (they change with the result page).
        activity.progress.addOnLayoutChangeListener { _, _, top, _, _, _, oldTop, _, _ ->
            if (top != oldTop && activity.panel.webKind == null) activity.panel.updatePeek()
        }
        // The keyboard's search key (no key event), or Enter from a hardware keyboard or a keyboard
        // without a search key. TextView reports a hardware Enter twice, on key down and key up,
        // both with the field's IME action: only the down submits, the up is consumed.
        activity.queryField.setOnEditorActionListener { _, a, e ->
            when {
                e != null && e.keyCode == android.view.KeyEvent.KEYCODE_ENTER -> {
                    if (e.action == android.view.KeyEvent.ACTION_DOWN) activity.actions.submitQuery()
                    true
                }
                e == null && a == EditorInfo.IME_ACTION_SEARCH -> { activity.actions.submitQuery(); true }
                else -> false
            }
        }
        activity.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.query_layout).setEndIconOnClickListener { activity.actions.submitQuery() }
        // The hint can wrap or change height: keep the lift by what is measured.
        activity.findViewById<View>(R.id.query_hint).addOnLayoutChangeListener { _, _, t, _, b, _, oldT, _, oldB ->
            if (b - t != oldB - oldT) keyboardLift.fit()
        }
        // Typing keeps the panel at half height (the field sits above the keyboard); drag up for more.
        activity.queryField.setOnFocusChangeListener { _, has ->
            if (has && activity.sheet.state == BottomSheetBehavior.STATE_HIDDEN) activity.panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        }
        activity.queryField.doAfterTextChanged { activity.syncSearchHint() }
        activity.syncSearchHint()
        activity.findViewById<View>(R.id.web_close).setOnClickListener { activity.panel.closeWeb() }
        activity.findViewById<View>(R.id.web_browser).setOnClickListener { activity.panel.web?.url?.let { activity.share.open(it) } }
        if (activity.idlePending) { activity.idlePending = false; idleContent() }
        activity.panel.updatePeek()
        activity.sheetView.post { activity.panel.updatePeek() }
    }

    /** The resting panel content: whole-screen actions and the hint. */
    fun leaveTextInPanel() = modesCtl.setText(false, stay = true)

    fun idleContent() {
        activity.results.removeAllViews()
        // The others are in the More menu. Search and Translate stand where a selection's have their place.
        activity.renderer.setActions(
            Triple(activity.getString(R.string.ov_search_screen_action), R.drawable.ic_image_search) { activity.actions.searchImage(ImageSearchRequest.WholeScreen) },
            Triple(activity.getString(R.string.ov_text), R.drawable.ic_text) { activity.modes.check(R.id.mode_text) },
            Triple(activity.getString(R.string.ov_sound_action), R.drawable.ic_sound) { activity.sound.open() },
            Triple(activity.getString(R.string.ov_translate), R.drawable.ic_translate) { activity.modes.check(R.id.mode_translate) },
        )
        activity.renderer.note(activity.getString(R.string.ov_select_hint))
    }

    /** New result cards and option chips fade and rise in, slightly staggered. */
    fun animateChildren(g: ViewGroup) {
        if (!Prefs.animations) return
        g.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View, child: View) {
                if (activity.quietAdds) return
                val i = (parent as ViewGroup).indexOfChild(child).coerceAtMost(6)
                child.alpha = 0f; child.translationY = activity.dp(8).toFloat()
                child.animate().alpha(1f).translationY(0f).setStartDelay(i * 36L).setDuration(activity.motionDuration(MOTION_MEDIUM1, 280))
                    .setInterpolator(activity.motionEasing(com.google.android.material.R.attr.motionEasingStandardDecelerateInterpolator, DecelerateFallback)).start()
            }
            override fun onChildViewRemoved(parent: View, child: View) { child.animate().cancel() }
        })
    }

    /** Opening: the screen glows up from the edge, the controls slide in. */
    fun intro() {
        if (!Prefs.animations) return
        activity.lens.intro()
        activity.findViewById<View>(R.id.top).apply {
            alpha = 0f; translationY = -activity.dp(16).toFloat()
            animate().alpha(1f).translationY(0f).setStartDelay(activity.motionDuration(MOTION_SHORT2, 120)).setDuration(activity.motionDuration(MOTION_MEDIUM4, 400)).setInterpolator(activity.emphasizedEasing()).start()
        }
        if (!activity.sheet.isHideable) activity.sheetView.apply {
            translationY = activity.dp(140).toFloat()
            animate().translationY(0f).setDuration(activity.motionDuration(MOTION_LONG2, 500)).setInterpolator(activity.emphasizedEasing()).start()
        }
    }

    /** Closes with the controls sliding away and the frozen screen fading into the live one. */
    fun dismiss() {
        if (activity.closing) return
        activity.closing = true; activity.smartGen.next()
        activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        if (!Prefs.animations) { activity.finish(); return }
        activity.sheetView.animate().translationY(activity.dp(220).toFloat()).setDuration(activity.motionDuration(MOTION_MEDIUM1, 260)).setInterpolator(activity.motionEasing(com.google.android.material.R.attr.motionEasingEmphasizedAccelerateInterpolator, android.view.animation.AccelerateInterpolator())).start()
        activity.floatBar.animate().translationY(activity.dp(40).toFloat()).alpha(0f).setDuration(activity.motionDuration(MOTION_SHORT4, 210)).start()
        activity.findViewById<View>(R.id.top).animate().alpha(0f).translationY(-activity.dp(16).toFloat()).setDuration(activity.motionDuration(MOTION_SHORT4, 210)).start()
        activity.findViewById<View>(R.id.root).animate().alpha(0f).setStartDelay(activity.motionDuration(MOTION_SHORT1, 60))
            .setDuration(activity.motionDuration(MOTION_MEDIUM1, 260))
            .setInterpolator(activity.motionEasing(com.google.android.material.R.attr.motionEasingEmphasizedAccelerateInterpolator, android.view.animation.AccelerateInterpolator()))
            .withEndAction { activity.finish() }.start()
    }

    private companion object {
        // Not const: library R ids are not compile-time constants, and a const read from a
        // lambda crashed at run time (NoSuchMethodError for the getter).
        val MOTION_SHORT1 = com.google.android.material.R.attr.motionDurationShort1
        val MOTION_SHORT2 = com.google.android.material.R.attr.motionDurationShort2
        val MOTION_SHORT4 = com.google.android.material.R.attr.motionDurationShort4
        val MOTION_MEDIUM1 = com.google.android.material.R.attr.motionDurationMedium1
        val MOTION_MEDIUM4 = com.google.android.material.R.attr.motionDurationMedium4
        val MOTION_LONG2 = com.google.android.material.R.attr.motionDurationLong2
    }

    /**
     * Opens Quesel's settings, optionally at a page, and closes the overlay first so the captured
     * screenshot does not stay in memory behind it. [dismiss] recycles the frame when the activity
     * is destroyed; background work keeps it alive until it returns.
     */
    fun openSettings(open: String? = null) {
        val intent = Intent(activity, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (open != null) intent.putExtra("open", open)
        activity.startActivity(intent)
        dismiss()
    }
    /** Wires the sheet, insets, top controls, floating bar, canvas and back handling, then opens. */
    fun start() {
        val activity = activity
        // The panel can be swiped away (and starts hidden) with the floating bar or when it is not
        // shown at start; otherwise it always keeps at least its collapsed strip.
        activity.sheet.isHideable = Prefs.floatingBar || !Prefs.panelAtStart
        activity.sheet.state = if (activity.sheet.isHideable) BottomSheetBehavior.STATE_HIDDEN else BottomSheetBehavior.STATE_COLLAPSED
        activity.sheet.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(v: View, state: Int) {
                keyboardLift.onState(state)
                activity.lens.panelExpanded = state == BottomSheetBehavior.STATE_EXPANDED
                if (state != BottomSheetBehavior.STATE_SETTLING && state != BottomSheetBehavior.STATE_DRAGGING) {
                    activity.panel.onSheetSettled(state)
                    keyboardLift.fit()
                    if (activity.selection.hasReveal()) activity.selection.follow()
                    activity.codeChips.reposition()
                    activity.applyLanguage() // the panel's own language selector shows or hides with it
                }
            }
            override fun onSlide(v: View, offset: Float) {
                val held = activity.panel.onSheetSlide()
                if (held != null) v.translationY = held // held in place while the bar grows into it
                else if (activity.selection.hasReveal()) activity.selection.follow()
                keyboardLift.onSlide()
            }
        })
        // The floating bar covers the bottom of the screen: code chips placed before it appeared
        // or grew would sit under it, out of reach.
        activity.floatBar.addOnLayoutChangeListener { _, _, t, _, b, _, oldT, _, oldB ->
            if (t != oldT || b != oldB) activity.codeChips.reposition()
        }
        val top = activity.findViewById<View>(R.id.top)
        val root = activity.findViewById<View>(R.id.root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            // Status bar is hidden over the frozen frame; keep the layout where it would be with it shown.
            activity.statusBarH = maxOf(activity.statusBarH, insets.getInsetsIgnoringVisibility(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top)
            // Without the bars on screen the system still opens them from this strip.
            activity.lens.topStrip.run { bar = activity.statusBarH; pull = maxOf(bar, insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemGestures()).top) }
            top.updatePadding(top = maxOf(bars.top, activity.statusBarH) + activity.dp(4))
            activity.bottomInset = maxOf(bars.bottom, ime.bottom)
            if (activity.sheetReady) activity.sheetContent.updatePadding(bottom = activity.bottomInset)
            keyboardLift.onIme(ime.bottom)
            if (activity.sheetReady) keyboardLift.fit()
            // The pull-up arrow fills the old 16 dp gap and the navigation area under the bar, so
            // the bar stays where it was. Taps in the gesture area reach the app; navigation
            // buttons take theirs, so above those the arrow keeps a full 48 dp of its own.
            val tappable = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.tappableElement()).bottom
            activity.findViewById<View>(R.id.float_pull).updateLayoutParams { height = maxOf(activity.dp(16) + bars.bottom, tappable + activity.dp(48)) }
            // Fully expanded, the panel stops below the (captured) status bar and camera cutout.
            activity.sheet.expandedOffset = maxOf(bars.top, activity.statusBarH)
            activity.panel.updatePeek()
            insets
        }
        activity.sheetView.post { activity.panel.updatePeek() }
        // The frozen frame already contains the status bar; a live one on top would double the clock.
        androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(androidx.core.view.WindowInsetsCompat.Type.statusBars())
        }

        activity.findViewById<View>(R.id.close).apply {
            visibility = if (Prefs.showClose) View.VISIBLE else View.GONE
            setOnClickListener { dismiss() }
        }
        activity.findViewById<View>(R.id.settings).apply {
            visibility = if (Prefs.showSettings) View.VISIBLE else View.GONE
            setOnClickListener { openSettings() }
        }
        activity.findViewById<View>(R.id.more).setOnClickListener { activity.showMoreMenu(it) }
        activity.findViewById<View>(R.id.lang_chip).setOnClickListener { activity.menu.showLanguagePicker() }
        activity.modes.visibility = if (Prefs.showModes) View.VISIBLE else View.GONE
        val source = activity.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.source)
        source.visibility = if (Prefs.showSource) View.VISIBLE else View.GONE
        source.check(if (Prefs.showSource && Prefs.online) R.id.source_online else R.id.source_device)
        source.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            org.quesel.ui.Haptics.tick(activity.findViewById(R.id.root), android.view.HapticFeedbackConstants.CLOCK_TICK)
            val on = id == R.id.source_online
            if (on == activity.online) return@addOnButtonCheckedListener
            Prefs.online = on; activity.reader.reset()
            // The switch is the later choice: an earlier chip pick no longer applies.
            activity.translationRoute.sourceSwitched()
            // Every area's stored plan named the source just left; none may come back with a resize.
            activity.selection.sourceSwitched()
            // Re-run what is on screen with the other source.
            when {
                activity.lens.modes.translate -> { activity.lens.overlays = emptyList(); activity.actions.enterTranslate() }
                activity.lens.modes.text -> activity.selection.enterText()
                else -> {
                    // Only actions that read the screen depend on the source; an image search or
                    // "none" must not run again (an image search would upload the picture twice).
                    val action = if (activity.selText != null) SelectionAction.TEXT else activity.areas.current?.action ?: SelectionAction.TEXT
                    if (SelectionRetry.usesSource(action)) activity.selRectF?.let { activity.selection.onSelection(it, action) }
                }
            }
        }
        activity.modes.addOnButtonCheckedListener { _, id, checked ->
            if (activity.syncingModes) return@addOnButtonCheckedListener
            org.quesel.ui.Haptics.tick(activity.findViewById(R.id.root), android.view.HapticFeedbackConstants.CLOCK_TICK)
            when (id) { R.id.mode_text -> modesCtl.setText(checked); R.id.mode_translate -> modesCtl.setTranslate(checked) }
        }
        val search = activity.findViewById<com.google.android.material.search.SearchBar>(R.id.float_search)
        fun openPanel() {
            activity.panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        }
        fun openSearch() {
            openPanel()
            activity.queryField.requestFocus()
            activity.getSystemService(InputMethodManager::class.java).showSoftInput(activity.queryField, 0)
        }
        fun screenAction() {
            when (Prefs.screenAction) {
                ScreenAction.TRANSCRIBE -> activity.selection.transcribeScreen()
                ScreenAction.TRANSLATE -> modesCtl.setTranslate(true)
                ScreenAction.CHAT -> activity.chatActions.chat(whole = true)
                ScreenAction.IMAGE -> activity.actions.searchImage(ImageSearchRequest.WholeScreen)
            }
        }
        search.setOnClickListener { openSearch() }
        search.setNavigationOnClickListener { openSearch() }
        search.hideHintWithoutRoom()
        search.menu.findItem(R.id.float_search_image)?.setIcon(org.quesel.ui.ScreenButton.icon())
            ?.setTitle(org.quesel.ui.ScreenButton.label())
        search.menu.findItem(R.id.float_search_sound)?.isVisible = Prefs.policy(org.quesel.core.net.Feature.SOUND) != org.quesel.core.net.Policy.OFF
        search.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.float_search_image -> { screenAction(); true }
                R.id.float_search_sound -> { activity.sound.overApp(); true }
                else -> false
            }
        }
        // The flat arrow centred under the bar hides the controls (the default) or pulls the full
        // box up; an upward swipe on it always opens the panel.
        activity.findViewById<View>(R.id.float_pull).apply {
            setOnClickListener {
                if (Prefs.floatingBar && Prefs.pullAction == PullAction.HIDE_CONTROLS) activity.toggleControls() else openPanel()
            }
            val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
            setOnTouchListener(object : View.OnTouchListener {
                private var downY = 0f
                private var swiped = false
                override fun onTouch(v: View, e: android.view.MotionEvent): Boolean {
                    when (e.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> { downY = e.y; swiped = false }
                        android.view.MotionEvent.ACTION_MOVE ->
                            if (!swiped && downY - e.y > slop) { swiped = true; openPanel() }
                        // Consume the lift so the click does not open the box a second time.
                        android.view.MotionEvent.ACTION_UP -> if (swiped) { swiped = false; return true }
                        android.view.MotionEvent.ACTION_CANCEL -> swiped = false
                    }
                    return false
                }
            })
        }
        activity.syncPullArrow()
        activity.findViewById<View>(R.id.float_text).setOnClickListener { modesCtl.toggleText() }
        activity.findViewById<View>(R.id.float_circle).setOnClickListener { modesCtl.toggleCircle() }
        activity.findViewById<View>(R.id.float_translate).setOnClickListener { modesCtl.toggleTranslate() }
        activity.findViewById<View>(R.id.float_live).setOnClickListener { activity.actions.startLiveTranslate() }
        activity.findViewById<View>(R.id.float_transcribe).setOnClickListener { activity.selection.transcribeScreen() }

        activity.lens.onSelect = { activity.panel.consent.clear(); activity.taps.circled(it) }
        activity.lens.onEdit = { activity.panel.consent.clear(); activity.selection.editSelection(it) }
        activity.lens.onTapSelect = { square, x, y -> activity.panel.consent.clear(); activity.taps.select(square, x, y) }
        // Selected words stay above the panel: the screen moves up with it, as for a circled area.
        activity.lens.onText = { t -> activity.panel.consent.clear(); activity.menu.showTextBar(t); activity.lens.textSelectionBounds()?.let { activity.selection.reveal(android.graphics.RectF(it), activity.lens.textHandleHeight()) } }
        activity.lens.onTextMoving = { activity.menu.hideTextBar() }
        activity.lens.onTextCleared = { activity.panel.consent.clear(); activity.menu.dismissTextBar(); activity.selection.textCleared() }
        activity.lens.onWordsTaken = { activity.panel.consent.clear(); activity.selection.wordsTaken() }
        activity.lens.onClearSelection = { activity.panel.consent.clear(); activity.selection.showIdle() }
        activity.lens.onCode = { activity.panel.consent.clear(); activity.panel.endResults(clearPage = true); activity.renderer.showCodes(listOf(it), true) }

        activity.onBackPressedDispatcher.addCallback(activity, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Back closes the results (not page history: result pages redirect, so going back
                // inside them can land on the same page again).
                if (activity.panel.webKind != null) { activity.panel.closeWeb(); return } else if (activity.sound.showing) { activity.sound.close(); return }
                if (activity.lens.modes.text || activity.lens.modes.translate || activity.lens.selection != null || activity.lens.hasSelectedText) {
                    activity.selection.enterSelect()
                } else dismiss()
            }
        })

        org.quesel.capture.Shot.mark("views")
        if (org.quesel.BuildConfig.DEBUG) {
            val decor = activity.window.decorView
            decor.viewTreeObserver.addOnDrawListener(object : android.view.ViewTreeObserver.OnDrawListener {
                private var done = false
                override fun onDraw() {
                    if (done) return
                    // Not removable while it is being dispatched, and the observer may be replaced.
                    done = true
                    org.quesel.capture.Shot.mark("first draw")
                    decor.post { decor.viewTreeObserver.removeOnDrawListener(this) }
                }
            })
        }
        activity.reader.preRead()
        activity.selection.offerWords()
        activity.selection.showIdle()
        intro()
        activity.menu.syncLanguage()
        // The opening tick needs an attached window; the decor is attached after onResume.
        activity.findViewById<View>(R.id.root).post {
            org.quesel.ui.Haptics.tick(activity.findViewById(R.id.root), android.view.HapticFeedbackConstants.CONFIRM)
        }
        if (Prefs.autoQr) activity.selection.scanScreenCodes()
        // A mode from the trigger wins; none (or "default") is the start-mode setting, and an
        // unknown one opens in Select, as the plain string did.
        val asked = activity.intent.getStringExtra("mode")?.let { CaptureMode.of(it) ?: CaptureMode.SELECT }
        when (asked?.takeIf { it != CaptureMode.DEFAULT } ?: Prefs.activateMode) {
            CaptureMode.TEXT -> modesCtl.setText(true)
            CaptureMode.TRANSLATE -> modesCtl.setTranslate(true)
            else -> Unit
        }
        org.quesel.capture.LiveSound.takeHandoff()?.let { left -> activity.workRoot.post { activity.sound.resume(left) } } // once laid out
        activity.objects.start() // after the mode: Text and Translate need no objects
    }

}
