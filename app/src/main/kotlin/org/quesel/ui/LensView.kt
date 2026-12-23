package org.quesel.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.google.android.material.color.MaterialColors
import org.quesel.ml.Code
import org.quesel.ui.lens.AreaMarks
import org.quesel.ui.lens.AreaShape
import org.quesel.ui.lens.CornerDrag
import org.quesel.ui.lens.LensBadges
import org.quesel.ui.lens.LensMode
import org.quesel.ui.lens.LensEffects
import org.quesel.ui.lens.LensOverlays
import org.quesel.ui.lens.ObjectMarks
import org.quesel.ui.lens.OverlayModes
import org.quesel.ui.lens.TextSelection
import org.quesel.ui.lens.WordTaps
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import org.quesel.core.ui.EdgePull
import org.quesel.core.geom.TurnedBox

/**
 * Full-screen frozen frame with circle/scribble/tap selection, resizable selection corners,
 * word-level text selection over OCR results, code highlights and translation overlays.
 * All geometry is kept in screenshot (image) pixels; the view maps it with one matrix.
 * The animated overlays and the text selection live in [LensEffects] and [TextSelection].
 */
class LensView(c: Context) : View(c) {
    /** A selectable word: [rect] is its upright box in image pixels, [turned] the one it fills on a slanted line. */
    class Word(val rect: RectF, val text: String, val line: Int, val turned: TurnedBox? = null) {
        val box = turned ?: TurnedBox(rect.centerX(), rect.centerY(), rect.width(), rect.height(), 0f)
        fun onLine(n: Int) = Word(rect, text, n, turned)
    }
    /**
     * A translated block: [lineH] is the original line height in frame pixels, [pitch] its row
     * spacing (0: one row); [rect] is upright in image pixels and is drawn turned by [angle]
     * degrees about its centre.
     */
    class Overlay(val rect: RectF, val text: String, val bg: Int, val fg: Int, val lineH: Float, val angle: Float = 0f, val pitch: Float = 0f) {
        internal var layout: android.text.StaticLayout? = null
        internal var layoutW = -1
        internal var layoutH = Float.NaN
        internal var layoutD = Float.NaN
        fun withText(t: String) = Overlay(rect, t, bg, fg, lineH, angle, pitch)
        /** Where a [layout] starts inside a block [height] tall; see [OverlayDraw.draw]. */
        fun textTop(layout: android.text.StaticLayout, height: Float, d: Float): Float {
            val gap = max(0f, height - layout.height)
            val scale = height / max(1f, rect.height() + 4 * d)
            return if (rect.height() > 1.6f * lineH) min(gap / 2, max(0f, (lineH * scale - layout.getLineBottom(0)) / 2)) else gap / 2
        }
    }
    var frame: Bitmap? = null; set(v) { field = v; requestLayout(); invalidate() }
    /** Text and Translate are independent toggles; Text can circle instead of selecting words. */
    var modes = OverlayModes()
        set(v) {
            val textOn = v.text && !field.text
            field = v
            syncWords()
            // Words that were there already, tappable, now light up.
            if (textOn && textSelection.words.isNotEmpty()) fade { wordsT = it }
            invalidate()
        }
    /** Select offers the screen's words too: they can be tapped but are not highlighted ([WordTaps]). */
    var readyWords = false
        set(v) { field = v; syncWords() }
    /** The single mode older code reads; see [OverlayModes.mode]. */
    val mode: LensMode get() = modes.mode
    var selection: RectF? = null; private set
    /** The results panel is fully expanded: the object glow hides while its content covers the screen. */
    var panelExpanded = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    /** Every selected area in image pixels and the one being edited; badges show when there are several. */
    var areas: List<RectF> = emptyList(); set(v) { field = v; invalidate() }
    var active = 0; set(v) { field = v; invalidate() }
    /** Per area, the object it was snapped to; null where none is known. */
    internal var shapes: List<AreaShape?> = emptyList(); set(v) { field = v; invalidate() }
    /** The next gesture starts another area instead of moving the active one. */
    var addMode = false
    var busy = false; set(v) { field = v; effects.busy = v; invalidate() }
    var codes: List<Code> = emptyList(); set(v) { field = v; invalidate() }
    /** The screen's words, kept while the translation's own words are selectable. */
    var originalWords: List<Word> = emptyList()
        set(v) { field = v; syncWords() }
    /** The words the current modes select: the screen's, the translation's, or none. */
    var words: List<Word>
        get() = textSelection.words
        set(v) { originalWords = v }
    /** Each translated overlay's box (frame pixels) with its words. */
    private var translatedWords: List<Pair<RectF, List<Word>>> = emptyList()
    // The translation's words with the screen's untranslated ones, built for these two inputs.
    private var mixed: List<Word> = emptyList()
    private var mixedOf: Pair<Any, Any>? = null
    var overlays: List<Overlay> = emptyList()
        set(v) {
            if (field.isEmpty() && v.isNotEmpty()) fade { ovT = it }
            field = v
            scheduleTranslatedWords()
            invalidate()
        }
    /** False while a tap compares with the original; Text then selects the screen's own words. */
    var showOverlays = true; set(v) { field = v; syncWords(); invalidate() }

    /**
     * Text is still being read in Text mode: per the setting, a soft light in the accent colours
     * runs around the screen edge, or a band scans down the screen; it fades in and out with the state.
     */
    var reading = false
        set(v) {
            if (field == v) return
            field = v
            effects.reading = v
        }

    var onSelect: (RectF) -> Unit = {}
    /** The active area's corners were dragged; it stays the same area. */
    var onEdit: (RectF) -> Unit = {}
    /** A tap: the fixed square and the tapped point, both in frame pixels. The activity may replace the square with the object. */
    var onTapSelect: (RectF, Float, Float) -> Unit = { _, _, _ -> }
    /** Words were selected (finger lifted); the selection can then be changed with the handles. */
    var onText: (String) -> Unit = {}
    /** The text selection was cleared (a tap outside the words). */
    var onTextCleared: () -> Unit = {}
    /** A handle or the finger is moving the text selection (the action bar hides meanwhile). */
    var onTextMoving: () -> Unit = {}
    /** Words were taken in Select: they replace the selected area. */
    var onWordsTaken: () -> Unit = {}
    var onCode: (Code) -> Unit = {}
    /** Translate mode: a tap with a selection clears it (the overlays stay). */
    var onClearSelection: () -> Unit = {}

    private val d = context.dpF(1f)
    private val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4.toInt())
    private val tertiary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorTertiary, 0xFF7D5260.toInt())
    private val m = Matrix(); private val inv = Matrix()
    private val dimPaint = Paint().apply { color = 0x66000000 }
    /** Draws the frozen screen with the appearance filter (display only; analysis uses the raw frame). */
    private val framePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = Theming.captureFilter() }
    private val overlayLayerPaint = Paint()
    private val rawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var wordsT = 1f
    private var ovT = 1f
    private var selT = 1f
    // Canvas text: a screenshot annotation needs a literal size, which the M3 type scale cannot express.
    private val badgeText = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textAlign = Paint.Align.CENTER }
    private val badgeFm = Paint.FontMetrics()
    // 13 sp in the canvas paint, set here and on a configuration change: onDraw draws every frame.
    private fun updateBadgeTextSize() {
        badgeText.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
    }

    private val effects = LensEffects(this, primary, tertiary)
    /** The objects found on the frozen screen at open: their glow and the tap hit test. */
    internal val objectMarks = ObjectMarks(this)
    private val areaMarks = AreaMarks(d, primary)
    private val textSelection = TextSelection(
        this, d, primary,
        toImage = { x, y -> toImage(x, y) },
        onCodeAt = { x, y -> codeAt(x, y)?.let { Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK); onCode(it) } != null },
    )

    private val wordTaps = WordTaps(this, textSelection)
    /** Height of the strip at the top where a swipe down belongs to the system (status bar, notifications). */
    var topEdge = 0

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5 * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE
    }
    private val glowPaint = Paint(strokePaint).apply { strokeWidth = 12 * d; maskFilter = android.graphics.BlurMaskFilter(8 * d, android.graphics.BlurMaskFilter.Blur.NORMAL) }
    // One gradient moved by a matrix each frame: not a new shader per lasso frame.
    private val glowMatrix = Matrix()
    private val glowShader = LinearGradient(0f, 0f, 1f, 1f, primary, tertiary, Shader.TileMode.CLAMP)
    private val cornerPaint = Paint(strokePaint).apply { strokeWidth = 4 * d; color = Color.WHITE }
    private val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d }

    private val path = Path(); private val cornerPath = Path()
    private var drawing = false
    private var fromEdge = false
    private var pulling = false // so far the stroke is the system's swipe from its own edge
    private var pathBounds = RectF()
    private val corner = CornerDrag()
    private var shapesFrom: List<AreaShape?> = emptyList() // what a cancelled corner drag goes back to
    private var downX = 0f; private var downY = 0f
    private val tmp = RectF(); private val pts = FloatArray(2)
    private val selView = RectF()
    private var lastTickX = 0f; private var lastTickY = 0f
    private var lassoTicked = false
    /** Bounds scratch for drawing code highlights: onDraw must not allocate per code and frame. */
    private val codeBounds = RectF()

    init {
        textSelection.onText = { onText(it) }
        textSelection.onTextCleared = { onTextCleared() }
        textSelection.onTextMoving = { onTextMoving() }
        textSelection.onFirstWords = { fade { wordsT = it } }
        // Text with Translate: a tap away from the words compares, as in Translate alone.
        textSelection.onEmptyTap = { if (modes.translate) { Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK); showOverlays = !showOverlays } }
        codePaint.color = primary
        updateBadgeTextSize()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateBadgeTextSize() // font scale or density changed under the canvas text
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        syncMatrix()
        effects.onSizeChanged(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = syncMatrix()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        textSelection.cancel(); wordTaps.cancel()
        objectMarks.release()
        effects.release()
    }

    // The matrix and the words only change with the view size or the frame: a layout pass with
    // neither must not rebuild them (onLayout runs after every requestLayout).
    private var matrixW = -1
    private var matrixH = -1
    private var matrixFrame: Bitmap? = null
    private var frameScale = 1f // frame-to-view scale, cached for the touch paths
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private fun syncMatrix() {
        if (matrixW == width && matrixH == height && matrixFrame === frame) return
        matrixW = width
        matrixH = height
        matrixFrame = frame
        updateMatrix()
    }

    private fun updateMatrix() {
        textSelection.onMatrixChanged()
        val f = frame ?: return
        val s = min(width / f.width.toFloat(), height / f.height.toFloat())
        m.setScale(s, s)
        m.postTranslate((width - f.width * s) / 2, (height - f.height * s) / 2)
        m.invert(inv)
        frameScale = m.mapRadius(1f).coerceAtLeast(0.01f)
        rebuildNow()
    }

    // Translated blocks arrive one at a time: one posted rebuild per frame, not a rebuild and
    // re-sort of every word for every block.
    private var wordsPending = false

    private fun rebuildNow() {
        wordsPending = false
        rebuildTranslatedWords()
    }

    private fun scheduleTranslatedWords() {
        if (wordsPending) return
        wordsPending = true
        // Not attached: nothing runs the post, and the runnable would keep this view.
        if (isAttachedToWindow && post { rebuildNow() }) return
        rebuildNow()
    }

    /** Runs a 0..1 animation calling [set] on every frame (nothing with animations off). */
    private fun fade(ms: Long = 340, interp: android.animation.TimeInterpolator = android.view.animation.DecelerateInterpolator(), set: (Float) -> Unit) =
        effects.fade(ms, interp, set)

    /** Opening animation: the filter and glow fade in over the unchanged screen while a soft band sweeps up. */
    fun intro() = effects.intro()

    private fun toImage(x: Float, y: Float): FloatArray { pts[0] = x; pts[1] = y; inv.mapPoints(pts); return pts }
    private fun toView(r: RectF): RectF = toView(r, tmp)
    private fun toView(r: RectF, out: RectF): RectF { m.mapRect(out, r); return out }

    fun setSelection(r: RectF?) { selection = r; invalidate() }

    /** Chooses the word list the current toggles select, without rebuilding either list. */
    private fun syncWords() {
        val active = when {
            !modes.text -> if (readyWords && !modes.translate) originalWords else emptyList()
            // The words the user sees: the translation's once it is drawn, with the screen's
            // words that were not translated (English, numbers, labels); the screen's otherwise.
            modes.translate && showOverlays && translatedWords.isNotEmpty() -> mixedWords()
            else -> originalWords
        }
        if (textSelection.words !== active) textSelection.words = active
    }

    private fun mixedWords(): List<Word> {
        mixedOf?.let { if (it.first === translatedWords && it.second === originalWords) return mixed }
        mixed = mixWords(translatedWords, originalWords, 64f * d)
        mixedOf = translatedWords to originalWords
        return mixed
    }

    /**
     * The translation's selectable words, built by [buildTranslatedWords]; the list is only
     * replaced when the screen's overlays or the view size changed.
     */
    private fun rebuildTranslatedWords() {
        if (overlays.isEmpty() || width == 0 || height == 0) {
            if (translatedWords.isNotEmpty()) {
                translatedWords = emptyList()
                syncWords()
            }
            return
        }
        translatedWords = buildTranslatedWords(overlays, m, inv, d, width, height)
        syncWords()
    }

    /** Replaces the selection after inference and animates the brackets onto the object box. */
    fun refineSelection(r: RectF) {
        selection = r
        fade(context.motionDuration(com.google.android.material.R.attr.motionDurationMedium2, 320), android.view.animation.OvershootInterpolator(1.2f)) { selT = it }
        invalidate()
    }

    /** [r] (frame pixels) in this view's coordinates. */
    fun mapToView(r: RectF): RectF = RectF().also { m.mapRect(it, r) }

    override fun onDraw(c: Canvas) {
        val f = frame ?: return
        if (f.isRecycled) return
        // A tall stitched image does not fill the view: keep the live screen from showing at its sides.
        c.drawColor(0xFF000000.toInt())
        if (effects.introT < 1f && framePaint.colorFilter != null) {
            c.drawBitmap(f, m, rawPaint)
            framePaint.alpha = (255 * effects.introT).toInt(); c.drawBitmap(f, m, framePaint); framePaint.alpha = 255
        } else c.drawBitmap(f, m, framePaint)
        val state = modes
        val translations = state.translate && showOverlays
        if (translations) {
            // Under the screen's filter and effect, as part of the screen: their colours come from
            // the unfiltered screenshot, so on top they stood out from the text they replace.
            // Cached layouts keep their own paint: the layer also fades them in.
            overlayLayerPaint.colorFilter = framePaint.colorFilter; overlayLayerPaint.alpha = (255 * ovT).toInt()
            if (framePaint.colorFilter == null && ovT >= 1f) drawOverlays(c)
            else { val n = c.saveLayer(null, overlayLayerPaint); drawOverlays(c); c.restoreToCount(n) }
        }
        effects.drawIntro(c)
        objectMarks.draw(c, m, frameScale)
        val sel = selection
        if (translations) {
            // The overlays stay visible under the selection: translated words are washed, and a
            // circled area (Translate alone) keeps its brackets over the translated text.
            if (state.text) textSelection.drawSelected(c, m, wordsT)
            if (sel != null) drawSelectionMarks(c, sel)
            else if (busy) effects.drawBusyScan(c)
            drawLasso(c)
            return
        }

        if (state.text) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            effects.drawReading(c)
            // Undim every word with one clipped frame draw, not one full-screen draw per word.
            textSelection.draw(c, m, f, framePaint, wordsT)
        } else if (sel != null) {
            areaMarks.draw(c, m, areas, shapes, active, toView(sel, selView), selT)
            drawSelectionMarks(c, sel)
        } else {
            textSelection.drawSelected(c, m, 1f) // words tapped without Text
            if (busy) effects.drawBusyScan(c)
        }

        for (code in codes) {
            if (!code.bounds(codeBounds)) continue
            c.drawRoundRect(toView(codeBounds), 12 * d, 12 * d, codePaint)
        }

        drawLasso(c)
    }

    /** The brackets, badges and busy band of [sel], without the dim around it. */
    private fun drawSelectionMarks(c: Canvas, sel: RectF) {
        val r = toView(sel, selView)
        if (selT < 1f) r.inset(-(1 - selT) * 14 * d, -(1 - selT) * 14 * d) // brackets settle onto the region
        drawCorners(c, r)
        if (areas.size > 1) LensBadges.draw(c, areas, active, selection, m, d, primary, badgeText, badgeFm)
        if (busy) effects.drawBusyBand(c, r)
    }

    /** The circling stroke while the finger is down (Select, Text's circle and Translate). */
    private fun drawLasso(c: Canvas) {
        if (!drawing || pulling) return
        glowMatrix.setScale(pathBounds.width() + 1f, pathBounds.height() + 1f)
        glowMatrix.postTranslate(pathBounds.left, pathBounds.top)
        glowShader.setLocalMatrix(glowMatrix)
        glowPaint.shader = glowShader
        c.drawPath(path, glowPaint); c.drawPath(path, strokePaint)
    }

    private fun drawCorners(c: Canvas, r: RectF) {
        val len = min(28 * d, min(r.width(), r.height()) / 3); val rad = 14 * d
        val p = cornerPath.also {
            it.rewind()
            // four rounded brackets
            it.moveTo(r.left, r.top + len); it.lineTo(r.left, r.top + rad); it.quadTo(r.left, r.top, r.left + rad, r.top); it.lineTo(r.left + len, r.top)
            it.moveTo(r.right - len, r.top); it.lineTo(r.right - rad, r.top); it.quadTo(r.right, r.top, r.right, r.top + rad); it.lineTo(r.right, r.top + len)
            it.moveTo(r.right, r.bottom - len); it.lineTo(r.right, r.bottom - rad); it.quadTo(r.right, r.bottom, r.right - rad, r.bottom); it.lineTo(r.right - len, r.bottom)
            it.moveTo(r.left + len, r.bottom); it.lineTo(r.left + rad, r.bottom); it.quadTo(r.left, r.bottom, r.left, r.bottom - rad); it.lineTo(r.left, r.bottom - len)
        }
        // The dark halo is drawn wide and blurred, then the crisp white line on top.
        glowPaint.shader = null; glowPaint.color = 0x88000000.toInt()
        c.drawPath(p, glowPaint); glowPaint.color = Color.WHITE
        c.drawPath(p, cornerPaint)
    }

    private fun drawOverlays(c: Canvas) = LensOverlays.draw(c, overlays, m, d)

    // ------------------------------------------------------------------ touch
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (frame == null) return false
        val m = modes
        return when {
            m.circleDrag -> touchSelect(e, compareTap = m.translate) // a drag circles; with Translate a tap compares
            m.text -> textSelection.touch(e) // the words shown: the translation's or the screen's
            m.translate -> touchCompare(e) // Translate alone, circle off: a tap compares
            else -> touchSelect(e)
        }
    }

    private var compareX = 0f; private var compareY = 0f

    /** A tap compares with the original, or clears a selection made while circling was on. */
    private fun touchCompare(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { compareX = e.x; compareY = e.y }
            MotionEvent.ACTION_UP -> if (hypot(e.x - compareX, e.y - compareY) < 24 * d) {
                Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK)
                if (selection != null) onClearSelection() else showOverlays = !showOverlays
            }
        }
        return true
    }

    private fun touchSelect(e: MotionEvent, compareTap: Boolean = false): Boolean {
        val x = e.x; val y = e.y
        if (wordTaps.touch(e)) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x; downY = y; pulling = false
                // The hidden status bar still takes the touches on it; once the finger leaves it, the
                // touch arrives here as a new one, wherever it is by then, but keeps its older start.
                fromEdge = y < topEdge || e.eventTime > e.downTime
                val p = toImage(x, y)
                // Checked in frame coordinates: 36 dp on screen around the nearest corner.
                if (!addMode && selection?.let { corner.grab(it, p[0], p[1], 36 * d / frameScale) } == true) {
                    lastTickX = x; lastTickY = y; shapesFrom = shapes
                    Haptics.tick(this, HapticFeedbackConstants.CLOCK_TICK)
                } else {
                    codeAt(x, y)?.let { code ->
                        Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK)
                        wordTaps.leave(); onCode(code); return true
                    }
                    path.reset(); path.moveTo(x, y); pathBounds.set(x, y, x, y); drawing = true; lassoTicked = false
                    // Another area, or a choice among several, is not given up for a word.
                    if (!addMode && areas.size < 2) wordTaps.arm(x, y, frameScale)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (corner.held) {
                    val s = selection ?: run { corner.release(); invalidate(); return true }
                    val p = toImage(x, y)
                    val first = !corner.moved
                    // 24 dp on screen, converted to the frame's pixels: a zoomed-out tall shot
                    // stores a larger minimum than a zoomed-in one would.
                    if (!corner.drag(s, p[0], p[1], touchSlop / frameScale, 24 * d / frameScale)) return true
                    if (first) shapes = shapes.mapIndexed { i, o -> o.takeIf { i != active } } // a resized area is no longer that object
                    clampToFrame(s)
                    // A tick every few pixels while a corner is dragged, not on every touch event.
                    if (hypot(x - lastTickX, y - lastTickY) > 10 * d) {
                        lastTickX = x; lastTickY = y
                        Haptics.tick(this, HapticFeedbackConstants.CLOCK_TICK)
                    }
                } else if (drawing) {
                    pulling = isPull(x, y)
                    // The lasso starts once the finger travels; a tap gets only its snap tick.
                    if (!lassoTicked && !pulling && hypot(x - downX, y - downY) > touchSlop) {
                        lassoTicked = true; Haptics.tick(this, HapticFeedbackConstants.GESTURE_START)
                    }
                    for (i in 0 until e.historySize) { path.lineTo(e.getHistoricalX(i), e.getHistoricalY(i)); pathBounds.union(e.getHistoricalX(i), e.getHistoricalY(i)) }
                    path.lineTo(x, y); pathBounds.union(x, y)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (corner.held) { if (corner.moved) selection?.let(onEdit) }
                else if (drawing) {
                    drawing = false
                    val tap = pathBounds.width() < 24 * d && pathBounds.height() < 24 * d
                    // A pull opens the status bar; taken for a circle, it searched the top of the screen.
                    if (hypot(x - downX, y - downY) > touchSlop && isPull(x, y)) Unit
                    else if (tap && !addMode && areas.size < 2 && wordTaps.tap()) Unit
                    // Translate alone: a tap compares, or clears a selection the user already made.
                    else if (compareTap && tap) {
                        Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK)
                        if (selection != null) onClearSelection() else showOverlays = !showOverlays
                    } else {
                        val r: RectF = if (tap) {
                            // A tap selects a generous square around the point first; the activity
                            // replaces it with the object under the finger when smart selection has
                            // an answer ready (the square stays when nothing is found).
                            val half = min(width, height) * 0.22f
                            RectF(x - half, y - half, x + half, y + half)
                        } else RectF(pathBounds).apply { inset(-10 * d, -10 * d) }
                        val img = RectF(); inv.mapRect(img, r); clampToFrame(img)
                        if (img.width() > 8 && img.height() > 8) {
                            wordTaps.leave()
                            selection = img; fade(context.motionDuration(com.google.android.material.R.attr.motionDurationMedium4, 400), android.view.animation.OvershootInterpolator(1.2f)) { selT = it }
                            val p = toImage(x, y)
                            if (tap) onTapSelect(img, p[0], p[1]) else onSelect(img)
                            // A tap snapped to an object; a lasso has been drawn and closed.
                            Haptics.tick(this, if (tap) HapticFeedbackConstants.CONTEXT_CLICK else HapticFeedbackConstants.CONFIRM)
                        }
                    }
                }
                corner.release(); invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (corner.moved) { selection?.let(corner::restore); shapes = shapesFrom }
                drawing = false; corner.release(); invalidate()
            }
        }
        return true
    }

    private fun isPull(x: Float, y: Float) = fromEdge && EdgePull.isPull(x - downX, y - downY, pathBounds.width(), pathBounds.height())

    /** [WordTaps] took the gesture or a tap: nothing is circled. */
    internal fun wordsTaken() { drawing = false; invalidate(); onWordsTaken() }

    private fun clampToFrame(r: RectF) {
        val f = frame ?: return
        r.left = r.left.coerceIn(0f, f.width - 1f); r.right = r.right.coerceIn(r.left + 1, f.width.toFloat())
        r.top = r.top.coerceIn(0f, f.height - 1f); r.bottom = r.bottom.coerceIn(r.top + 1, f.height.toFloat())
    }

    private fun codeAt(x: Float, y: Float): Code? {
        // A finger is about 24 dp wide in view pixels; the image may be scaled down from that.
        val slop = context.dpF(24f) / frameScale
        val p = toImage(x, y)
        return codes.firstOrNull { code ->
            val r = code.bounds() ?: return@firstOrNull false
            p[0] >= r.left - slop && p[0] <= r.right + slop && p[1] >= r.top - slop && p[1] <= r.bottom + slop
        }
    }

    val hasSelectedText: Boolean get() = textSelection.textSel != null

    /** Clears the text selection (e.g. after an action from the selection bar). */
    fun clearTextSelection() = textSelection.clear()

    /** Union of the selected words, in frame coordinates (like [selection]). */
    fun textSelectionBounds(): RectF? = textSelection.bounds()

    /** See [TextSelection.area]. */
    fun textSelectionArea(): RectF? = textSelection.area(m)

    fun textHandleHeight(): Int = textSelection.handleHeight

    fun selectAllText() = textSelection.selectAll()
}
