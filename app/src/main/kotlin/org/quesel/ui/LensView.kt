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
import org.quesel.ui.lens.LensBadges
import org.quesel.ui.lens.LensMode
import org.quesel.ui.lens.LensEffects
import org.quesel.ui.lens.LensOverlays
import org.quesel.ui.lens.TextSelection
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen frozen frame with circle/scribble/tap selection, resizable selection corners,
 * word-level text selection over OCR results, code highlights and translation overlays.
 * All geometry is kept in screenshot (image) pixels; the view maps it with one matrix.
 * The animated overlays and the text selection live in [LensEffects] and [TextSelection].
 */
class LensView(c: Context) : View(c) {
    class Word(val rect: RectF, val text: String, val line: Int)
    /**
     * A translated block drawn over the original; [lineH] is the original line height in frame
     * pixels and [rect] is upright in image pixels, drawn turned by [angle] degrees about its centre.
     */
    /** A translated block: [lineH] is the original's line height, [pitch] its row spacing (0: one row). */
    class Overlay(val rect: RectF, val text: String, val bg: Int, val fg: Int, val lineH: Float, val angle: Float = 0f, val pitch: Float = 0f) {
        internal var layout: android.text.StaticLayout? = null
        internal var layoutW = -1
        fun withText(t: String) = Overlay(rect, t, bg, fg, lineH, angle, pitch)
    }
    var frame: Bitmap? = null; set(v) { field = v; requestLayout(); invalidate() }
    var mode = LensMode.SELECT
        set(v) {
            field = v
            if (textSelection.textSel != null) { textSelection.clear(); onTextCleared() }
            invalidate()
        }
    var selection: RectF? = null; private set
    /** Every selected area in image pixels and the one being edited; badges show when there are several. */
    var areas: List<RectF> = emptyList(); set(v) { field = v; invalidate() }
    var active = 0; set(v) { field = v; invalidate() }
    /** The next gesture starts another area instead of moving the active one. */
    var addMode = false
    var busy = false; set(v) { field = v; effects.busy = v; invalidate() }
    var codes: List<Code> = emptyList(); set(v) { field = v; invalidate() }
    var words: List<Word>
        get() = textSelection.words
        set(v) { textSelection.words = v }
    var overlays: List<Overlay> = emptyList(); set(v) { if (field.isEmpty() && v.isNotEmpty()) fade { ovT = it }; field = v; invalidate() }
    var showOverlays = true; set(v) { field = v; invalidate() }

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
    var onCode: (Code) -> Unit = {}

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
    private val textSelection = TextSelection(
        this, d, primary,
        toImage = { x, y -> toImage(x, y) },
        onCodeAt = { x, y -> codeAt(x, y)?.let { Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK); onCode(it) } },
    )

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
    private var pathBounds = RectF()
    private var dragCorner = -1
    private var downX = 0f; private var downY = 0f
    private val tmp = RectF(); private val pts = FloatArray(2)
    /** Scratch rects for per-area drawing: onDraw must not allocate for every area and frame. */
    private val areaTmp = RectF(); private val selView = RectF()
    private var lastTickX = 0f; private var lastTickY = 0f
    private var lassoTicked = false
    /** Bounds scratch for drawing code highlights: onDraw must not allocate per code and frame. */
    private val codeBounds = RectF()

    init {
        textSelection.onText = { onText(it) }
        textSelection.onTextCleared = { onTextCleared() }
        textSelection.onTextMoving = { onTextMoving() }
        textSelection.onFirstWords = { fade { wordsT = it } }
        codePaint.color = primary
        updateBadgeTextSize()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateBadgeTextSize() // font scale or density changed under the canvas text
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { updateMatrix(); effects.onSizeChanged(w, h) }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = updateMatrix()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        textSelection.cancel()
        effects.release()
    }

    private fun updateMatrix() {
        textSelection.onMatrixChanged()
        val f = frame ?: return
        val s = min(width / f.width.toFloat(), height / f.height.toFloat())
        m.setScale(s, s); m.postTranslate((width - f.width * s) / 2, (height - f.height * s) / 2)
        m.invert(inv)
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
        val translations = mode == LensMode.TRANSLATE && showOverlays
        if (translations) {
            // Under the screen's filter and effect, as part of the screen: their colours come from
            // the unfiltered screenshot, so on top they stood out from the text they replace.
            // Cached layouts keep their own paint: the layer also fades them in.
            overlayLayerPaint.colorFilter = framePaint.colorFilter; overlayLayerPaint.alpha = (255 * ovT).toInt()
            if (framePaint.colorFilter == null && ovT >= 1f) drawOverlays(c)
            else { val n = c.saveLayer(null, overlayLayerPaint); drawOverlays(c); c.restoreToCount(n) }
        }
        effects.drawIntro(c)
        if (translations) return

        val sel = selection
        if (mode == LensMode.TEXT) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            effects.drawReading(c)
            // Undim every word with one clipped frame draw, not one full-screen draw per word.
            textSelection.draw(c, m, f, framePaint, wordsT)
        } else if (sel != null) {
            val r = toView(sel, selView)
            c.save()
            if (areas.size > 1) areas.forEachIndexed { i, a -> c.clipOutRect(if (i == active) r else toView(a, areaTmp)) } else c.clipOutRect(r)
            dimPaint.alpha = (0x66 * selT).toInt()
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint); dimPaint.alpha = 0x66; c.restore()
            if (areas.size > 1) for (i in areas.indices) if (i != active) {
                val o = toView(areas[i], areaTmp); c.drawRoundRect(o, 6 * d, 6 * d, cornerPaint)
            }
            if (selT < 1f) r.inset(-(1 - selT) * 14 * d, -(1 - selT) * 14 * d) // brackets settle onto the region
            drawCorners(c, r)
            if (areas.size > 1) LensBadges.draw(c, areas, active, selection, m, d, primary, badgeText, badgeFm)
            if (busy) effects.drawBusyBand(c, r)
        } else if (busy) effects.drawBusyScan(c)

        for (code in codes) {
            if (!code.bounds(codeBounds)) continue
            c.drawRoundRect(toView(codeBounds), 12 * d, 12 * d, codePaint)
        }

        if (drawing) {
            glowMatrix.setScale(pathBounds.width() + 1f, pathBounds.height() + 1f)
            glowMatrix.postTranslate(pathBounds.left, pathBounds.top)
            glowShader.setLocalMatrix(glowMatrix)
            glowPaint.shader = glowShader
            c.drawPath(path, glowPaint); c.drawPath(path, strokePaint)
        }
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
        return when (mode) {
            LensMode.SELECT -> touchSelect(e)
            LensMode.TEXT -> textSelection.touch(e)
            LensMode.TRANSLATE -> { if (e.actionMasked == MotionEvent.ACTION_UP) { showOverlays = !showOverlays }; true }
        }
    }

    private fun touchSelect(e: MotionEvent): Boolean {
        val x = e.x; val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x; downY = y
                dragCorner = if (addMode) -1 else selection?.let { cornerAt(it, x, y) } ?: -1
                if (dragCorner >= 0) {
                    lastTickX = x; lastTickY = y
                    Haptics.tick(this, HapticFeedbackConstants.CLOCK_TICK)
                } else {
                    codeAt(x, y)?.let { code ->
                        dragCorner = -2
                        Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK)
                        onCode(code); return true
                    }
                    path.reset(); path.moveTo(x, y); pathBounds.set(x, y, x, y); drawing = true; lassoTicked = false
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragCorner >= 0) {
                    val s = selection ?: run { dragCorner = -1; invalidate(); return true }
                    val p = toImage(x, y)
                    // 24 dp on screen, converted to the frame's pixels: a zoomed-out tall shot
                    // stores a larger minimum than a zoomed-in one would.
                    val minS = 24 * d / scale()
                    when (dragCorner) {
                        0 -> { s.left = min(p[0], s.right - minS); s.top = min(p[1], s.bottom - minS) }
                        1 -> { s.right = max(p[0], s.left + minS); s.top = min(p[1], s.bottom - minS) }
                        2 -> { s.right = max(p[0], s.left + minS); s.bottom = max(p[1], s.top + minS) }
                        3 -> { s.left = min(p[0], s.right - minS); s.bottom = max(p[1], s.top + minS) }
                    }
                    clampToFrame(s)
                    // A tick every few pixels while a corner is dragged, not on every touch event.
                    if (hypot(x - lastTickX, y - lastTickY) > 10 * d) {
                        lastTickX = x; lastTickY = y
                        Haptics.tick(this, HapticFeedbackConstants.CLOCK_TICK)
                    }
                } else if (drawing) {
                    // The lasso starts once the finger travels; a tap gets only its snap tick.
                    if (!lassoTicked && hypot(x - downX, y - downY) > ViewConfiguration.get(context).scaledTouchSlop) {
                        lassoTicked = true; Haptics.tick(this, HapticFeedbackConstants.GESTURE_START)
                    }
                    for (i in 0 until e.historySize) { path.lineTo(e.getHistoricalX(i), e.getHistoricalY(i)); pathBounds.union(e.getHistoricalX(i), e.getHistoricalY(i)) }
                    path.lineTo(x, y); pathBounds.union(x, y)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (dragCorner >= 0) { selection?.let(onEdit) }
                else if (drawing) {
                    drawing = false
                    val tap = pathBounds.width() < 24 * d && pathBounds.height() < 24 * d
                    val r: RectF = if (tap) {
                        // A tap selects a generous square around the point first; the activity
                        // replaces it with the object under the finger when smart selection has
                        // an answer ready (the square stays when nothing is found).
                        val half = min(width, height) * 0.22f
                        RectF(x - half, y - half, x + half, y + half)
                    } else RectF(pathBounds).apply { inset(-10 * d, -10 * d) }
                    val img = RectF(); inv.mapRect(img, r); clampToFrame(img)
                    if (img.width() > 8 && img.height() > 8) {
                        selection = img; fade(context.motionDuration(com.google.android.material.R.attr.motionDurationMedium4, 400), android.view.animation.OvershootInterpolator(1.2f)) { selT = it }
                        val p = toImage(x, y)
                        if (tap) onTapSelect(img, p[0], p[1]) else onSelect(img)
                        // A tap snapped to an object; a lasso has been drawn and closed.
                        Haptics.tick(this, if (tap) HapticFeedbackConstants.CONTEXT_CLICK else HapticFeedbackConstants.CONFIRM)
                    }
                }
                dragCorner = -1; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { drawing = false; dragCorner = -1; invalidate() }
        }
        return true
    }

    private fun clampToFrame(r: RectF) {
        val f = frame ?: return
        r.left = r.left.coerceIn(0f, f.width - 1f); r.right = r.right.coerceIn(r.left + 1, f.width.toFloat())
        r.top = r.top.coerceIn(0f, f.height - 1f); r.bottom = r.bottom.coerceIn(r.top + 1, f.height.toFloat())
    }

    /** The frame-to-view scale; a zero-size view or unset matrix has none, so a tiny stand-in. */
    private fun scale(): Float = m.mapRadius(1f).coerceAtLeast(0.01f)

    /**
     * The corner of [r] (frame pixels) nearest to view point [x], [y] within 36 dp on screen;
     * -1 when none is. Checked in frame coordinates, so no view rect or pair list is made per touch,
     * and the nearest corner wins when two hit zones overlap.
     */
    private fun cornerAt(r: RectF, x: Float, y: Float): Int {
        val p = toImage(x, y)
        val hit = 36 * d / scale()
        var best = -1
        var bestD = hit
        for (i in 0 until 4) {
            val cx = if (i == 0 || i == 3) r.left else r.right
            val cy = if (i < 2) r.top else r.bottom
            val dist = hypot(p[0] - cx, p[1] - cy)
            if (dist < bestD) { bestD = dist; best = i }
        }
        return best
    }

    private fun codeAt(x: Float, y: Float): Code? {
        // A finger is about 24 dp wide in view pixels; the image may be scaled down from that.
        val slop = context.dpF(24f) / m.mapRadius(1f).coerceAtLeast(0.01f)
        val p = toImage(x, y)
        return codes.firstOrNull { code ->
            val r = code.bounds() ?: return@firstOrNull false
            p[0] >= r.left - slop && p[0] <= r.right + slop && p[1] >= r.top - slop && p[1] <= r.bottom + slop
        }
    }

    /** Clears the text selection (e.g. after an action from the selection bar). */
    fun clearTextSelection() = textSelection.clear()

    /** Union of the selected words, in frame coordinates (like [selection]). */
    fun textSelectionBounds(): RectF? = textSelection.bounds()

    fun selectAllText() = textSelection.selectAll()
}
