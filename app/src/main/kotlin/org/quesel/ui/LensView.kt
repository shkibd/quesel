package org.quesel.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.text.StaticLayout
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.google.android.material.color.MaterialColors
import org.quesel.ml.Code
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen frozen frame with circle/scribble/tap selection, resizable selection corners,
 * word-level text selection over OCR results, code highlights and translation overlays.
 * All geometry is kept in screenshot (image) pixels; the view maps it with one matrix.
 */
class LensView(c: Context) : View(c) {
    enum class Mode { SELECT, TEXT, TRANSLATE }

    class Word(val rect: RectF, val text: String, val line: Int)
    /** A translated block drawn over the original; [lineH] is the original line height in frame pixels. */
    /** [rect] is upright in image pixels; it is drawn turned by [angle] degrees about its centre. */
    class Overlay(val rect: RectF, val text: String, val bg: Int, val fg: Int, val lineH: Float, val angle: Float = 0f) {
        internal var layout: StaticLayout? = null
        internal var layoutW = -1
    }
    var frame: Bitmap? = null; set(v) { field = v; requestLayout(); invalidate() }
    var mode = Mode.SELECT; set(v) { field = v; textSel = null; invalidate() }
    var selection: RectF? = null; private set
    /** Every selected area in image pixels and the one being edited; badges show when there are several. */
    var areas: List<RectF> = emptyList(); set(v) { field = v; invalidate() }
    var active = 0; set(v) { field = v; invalidate() }
    /** The next gesture starts another area instead of moving the active one. */
    var addMode = false
    var busy = false; set(v) { field = v; if (v) shimmer.start() else if (!reading || readStyle != "scan") shimmer.cancel(); invalidate() }
    var codes: List<Code> = emptyList(); set(v) { field = v; invalidate() }
    var words: List<Word> = emptyList(); set(v) {
        wordClipStale = true
        if (field.isEmpty() && v.isNotEmpty()) fade { wordsT = it }
        // More words arriving (text found in pictures later) keep the selection: its first and
        // last word are found again in the new, re-sorted list.
        val old = field; val sel = textSel
        field = v
        if (sel != null) {
            val a = v.indexOfFirst { it.rect == old[sel.first].rect && it.text == old[sel.first].text }
            val b = v.indexOfFirst { it.rect == old[sel.last].rect && it.text == old[sel.last].text }
            if (a in 0..b) textSel = a..b else { textSel = null; onTextCleared() }
        }
        invalidate()
    }
    var overlays: List<Overlay> = emptyList(); set(v) { if (field.isEmpty() && v.isNotEmpty()) fade { ovT = it }; field = v; invalidate() }
    var showOverlays = true; set(v) { field = v; invalidate() }

    /**
     * Text is still being read in Text mode: per the setting, a soft light in the accent colours
     * runs around the screen edge, or a band scans down the screen; it fades in and out with the state.
     */
    var reading = false; set(v) {
        if (field == v) return
        field = v
        readFade?.cancel()
        if (v && readStyle == "glow" && !readSpin.isStarted) readSpin.start()
        if (v && readStyle == "scan" && !shimmer.isStarted) shimmer.start()
        readFade = ValueAnimator.ofFloat(readT, if (v) 1f else 0f).apply {
            duration = if (v) 360 else 520
            addUpdateListener { readT = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (!reading) { readSpin.cancel(); if (!busy) shimmer.cancel() } }
            })
            start()
        }
    }
    private var readT = 0f
    private val readStyle = org.quesel.Prefs.readingAnim
    private var readAngle = 0f
    private var readFade: ValueAnimator? = null
    private val readSpin = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2600; repeatCount = ValueAnimator.INFINITE; interpolator = android.view.animation.LinearInterpolator()
        addUpdateListener { readAngle = it.animatedValue as Float; invalidate() }
    }
    private val readPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val readMatrix = Matrix()
    private var readShader: android.graphics.SweepGradient? = null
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
    private val d = resources.displayMetrics.density
    private val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4.toInt())
    private val tertiary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorTertiary, 0xFF7D5260.toInt())
    private val m = Matrix(); private val inv = Matrix()
    private val dimPaint = Paint().apply { color = 0x66000000 }
    /** Draws the frozen screen with the appearance filter (display only; analysis uses the raw frame). */
    private val framePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = Theming.captureFilter() }
    private val rawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    // Animation progress (0..1; 1 = settled). With animations off everything stays at 1.
    private val animated = org.quesel.Prefs.animations
    private var introT = 1f
    private var selT = 1f
    private var wordsT = 1f
    private var ovT = 1f
    private val sweepPaint = Paint()

    /** Runs a 0..1 animation calling [set] on every frame (nothing with animations off). */
    private fun fade(ms: Long = 340, interp: android.animation.TimeInterpolator = android.view.animation.DecelerateInterpolator(), set: (Float) -> Unit) {
        if (!animated) return
        set(0f)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = interp
            addUpdateListener { set(it.animatedValue as Float); invalidate() }
        }.start()
    }

    /**
     * Opening animation: the filter and glow fade in over the unchanged screen while a soft
     * band in the accent colours sweeps up from the bottom edge, where the overlay was opened.
     */
    fun intro() = fade(950, android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)) { introT = it }
    private var effect: Theming.Overlay? = null
    private fun makeEffect(w: Int, h: Int) {
        effect?.release() // a rotation or IME resize replaces the bitmaps: free the old ones now
        effect = if (w > 0 && h > 0) Theming.Overlay(w, h).takeIf { !it.empty } else null
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5 * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE
    }
    private val glowPaint = Paint(strokePaint).apply { strokeWidth = 12 * d; maskFilter = BlurMaskFilter(8 * d, BlurMaskFilter.Blur.NORMAL) }
    private val cornerPaint = Paint(strokePaint).apply { strokeWidth = 4 * d; color = Color.WHITE }
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val wordSelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d }
    private val shimmerPaint = Paint()
    // One gradient per effect moved by a matrix each frame: not a new shader per frame.
    private val shimmerMatrix = Matrix(); private val shimmerShader = LinearGradient(0f, -60 * d, 0f, 0f, 0x00FFFFFF, 0x55FFFFFF, Shader.TileMode.CLAMP)
    private val screenShader = LinearGradient(0f, -120 * d, 0f, 0f, 0x00FFFFFF, 0xFFFFFFFF.toInt(), Shader.TileMode.CLAMP)
    private val sweepShader = LinearGradient(0f, -1f, 0f, 1f, intArrayOf(0, tertiary, primary, 0), floatArrayOf(0f, 0.45f, 0.6f, 1f), Shader.TileMode.CLAMP)
    private val readBlur = BlurMaskFilter(8 * d, BlurMaskFilter.Blur.NORMAL)
    private var shimmerT = 0f
    private val shimmer = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100; repeatCount = ValueAnimator.INFINITE
        addUpdateListener { shimmerT = it.animatedValue as Float; invalidate() }
    }

    private val path = Path()
    private val cornerPath = Path(); private val wordClip = Path() // all word boxes: one frame draw, not one per word
    private var wordClipStale = true
    private var drawing = false
    private var pathBounds = RectF()
    private var dragCorner = -1
    private var textSel: IntRange? = null
    private var textAnchor = -1
    // The platform's own text selection handles (theme drawables), tinted with the accent colour.
    private val handles: Array<android.graphics.drawable.Drawable?> = context.obtainStyledAttributes(
        intArrayOf(android.R.attr.textSelectHandleLeft, android.R.attr.textSelectHandleRight)).let { a ->
        Array(2) { i -> a.getDrawable(i)?.mutate()?.apply { setTint(primary) } }.also { a.recycle() }
    }
    /** 0 none, 1 start handle, 2 end handle being dragged. */
    private var dragHandle = 0
    /** Places the handles under the first and last selected word (hotspots as in TextView). */
    private fun layoutHandles(range: IntRange) {
        val first = RectF(toView(words[range.first].rect)); val last = RectF(toView(words[range.last].rect))
        handles[0]?.let { h -> val w = h.intrinsicWidth; val x = (first.left - w * 3 / 4).toInt()
            h.setBounds(x, first.bottom.toInt(), x + w, first.bottom.toInt() + h.intrinsicHeight) }
        handles[1]?.let { h -> val w = h.intrinsicWidth; val x = (last.right - w / 4).toInt()
            h.setBounds(x, last.bottom.toInt(), x + w, last.bottom.toInt() + h.intrinsicHeight) }
    }

    private fun handleAt(x: Float, y: Float): Int {
        if (textSel == null) return 0
        val slop = 12 * d
        for (i in 0..1) handles[i]?.bounds?.let { b ->
            if (x >= b.left - slop && x <= b.right + slop && y >= b.top - slop && y <= b.bottom + slop) return i + 1
        }
        return 0
    }
    private var downX = 0f; private var downY = 0f
    private val tmp = RectF(); private val pts = FloatArray(2)
    /** Scratch rects for per-area drawing: onDraw must not allocate for every area and frame. */
    private val areaTmp = RectF(); private val selView = RectF()
    private val badgeFm = android.graphics.Paint.FontMetrics()
    private val badgeLabels = arrayOf("1", "2", "3", "4")
    private var lastTickX = 0f; private var lastTickY = 0f
    private var lassoTicked = false
    /** A finger resting on text without moving: the system's long-press tick. */
    private val longPressTick = Runnable {
        if (textAnchor >= 0 && dragHandle == 0) Haptics.tick(this, HapticFeedbackConstants.LONG_PRESS)
    }

    init {
        wordSelPaint.color = (primary and 0x00FFFFFF) or 0x66000000
        codePaint.color = primary
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { updateMatrix(); makeEffect(w, h); readShader = null }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = updateMatrix()

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(longPressTick); readSpin.cancel(); readFade?.cancel(); shimmer.cancel() }

    private fun updateMatrix() {
        wordClipStale = true
        val f = frame ?: return
        val s = min(width / f.width.toFloat(), height / f.height.toFloat())
        m.setScale(s, s); m.postTranslate((width - f.width * s) / 2, (height - f.height * s) / 2)
        m.invert(inv)
    }

    private fun buildWordClip() {
        wordClip.rewind(); for (w in words) { m.mapRect(tmp, w.rect); wordClip.addRect(tmp.left, tmp.top, tmp.right, tmp.bottom, Path.Direction.CW) }
        wordClipStale = false
    }

    private fun toImage(x: Float, y: Float): FloatArray { pts[0] = x; pts[1] = y; inv.mapPoints(pts); return pts }
    private fun toView(r: RectF): RectF = toView(r, tmp)
    private fun toView(r: RectF, out: RectF): RectF { m.mapRect(out, r); return out }

    fun setSelection(r: RectF?) { selection = r; invalidate() }

    /** Replaces the selection after inference and animates the brackets onto the object box. */
    fun refineSelection(r: RectF) {
        selection = r
        fade(320, android.view.animation.OvershootInterpolator(1.2f)) { selT = it }
        invalidate()
    }

    /** [r] (frame pixels) in this view's coordinates. */
    fun mapToView(r: RectF): RectF = RectF().also { m.mapRect(it, r) }

    override fun onDraw(c: Canvas) {
        val f = frame ?: return
        if (f.isRecycled) return
        // A tall stitched image does not fill the view: keep the live screen from showing at its sides.
        c.drawColor(0xFF000000.toInt())
        if (introT < 1f && framePaint.colorFilter != null) {
            c.drawBitmap(f, m, rawPaint)
            framePaint.alpha = (255 * introT).toInt(); c.drawBitmap(f, m, framePaint); framePaint.alpha = 255
        } else c.drawBitmap(f, m, framePaint)
        effect?.draw(c, introT)
        if (introT < 1f) drawSweep(c)

        if (mode == Mode.TRANSLATE && showOverlays) {
            // Cached layouts keep their own paint: fade the whole layer in instead.
            if (ovT < 1f) { val n = c.saveLayerAlpha(null, (255 * ovT).toInt()); drawOverlays(c); c.restoreToCount(n) } else drawOverlays(c)
            return
        }

        val sel = selection
        if (mode == Mode.TEXT) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            if (readT > 0f) when (readStyle) {
                "glow" -> drawReading(c)
                "scan" -> drawScreenShimmer(c, readT)
            }
            val range = textSel
            // Undim every word with one clipped frame draw, not one full-screen draw per word (~440 on a dense screen).
            if (words.isNotEmpty()) {
                if (wordClipStale) buildWordClip()
                val n = c.save(); c.clipPath(wordClip); c.drawBitmap(f, m, framePaint); c.restoreToCount(n)
            }
            words.forEachIndexed { i, w ->
                val r = toView(w.rect)
                val p = if (range != null && i in range) wordSelPaint else wordPaint
                val a0 = p.alpha; p.alpha = (a0 * wordsT).toInt()
                c.drawRoundRect(r, 4 * d, 4 * d, p); p.alpha = a0
            }
            if (range != null && range.last < words.size) { layoutHandles(range); handles.forEach { it?.draw(c) } }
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
            if (areas.size > 1) drawBadges(c)
            if (busy) {
                val y = r.top + r.height() * shimmerT
                shimmerMatrix.setTranslate(0f, y); shimmerShader.setLocalMatrix(shimmerMatrix)
                shimmerPaint.alpha = 255; shimmerPaint.shader = shimmerShader
                c.save(); c.clipRect(r); c.drawRect(r.left, y - 60 * d, r.right, y, shimmerPaint); c.restore()
            }
        } else if (busy) drawScreenShimmer(c)

        for (code in codes) {
            val r = code.bounds() ?: continue
            c.drawRoundRect(toView(r), 12 * d, 12 * d, codePaint)
        }

        if (drawing) {
            glowPaint.shader = LinearGradient(pathBounds.left, pathBounds.top, pathBounds.right + 1, pathBounds.bottom + 1,
                primary, tertiary, Shader.TileMode.CLAMP)
            c.drawPath(path, glowPaint); c.drawPath(path, strokePaint)
        }
    }

    private fun drawScreenShimmer(c: Canvas, alpha: Float = 1f) {
        val y = height * shimmerT
        shimmerMatrix.setTranslate(0f, y); screenShader.setLocalMatrix(shimmerMatrix)
        shimmerPaint.alpha = (0x33 * alpha).toInt()
        shimmerPaint.shader = screenShader
        c.drawRect(0f, y - 120 * d, width.toFloat(), y, shimmerPaint)
    }

    private fun drawReading(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val sh = readShader ?: android.graphics.SweepGradient(w / 2, h / 2,
            intArrayOf(primary, tertiary, tertiary and 0x00FFFFFF, primary and 0x00FFFFFF, primary),
            floatArrayOf(0f, 0.22f, 0.5f, 0.78f, 1f)).also { readShader = it }
        readMatrix.setRotate(readAngle, w / 2, h / 2); sh.setLocalMatrix(readMatrix)
        readPaint.shader = sh
        val inset = 2 * d; val rad = 28 * d
        // A faint wide glow, then a thin line on top.
        readPaint.strokeWidth = 6 * d; readPaint.maskFilter = readBlur
        readPaint.alpha = (70 * readT).toInt()
        c.drawRoundRect(inset, inset, w - inset, h - inset, rad, rad, readPaint)
        readPaint.strokeWidth = 1.5f * d; readPaint.maskFilter = null
        readPaint.alpha = (150 * readT).toInt()
        c.drawRoundRect(inset, inset, w - inset, h - inset, rad, rad, readPaint)
    }

    private fun drawSweep(c: Canvas) {
        val band = height * 0.35f
        val y = height + band - (height + 2 * band) * introT // band centre, bottom to top
        val a = (kotlin.math.sin(Math.PI * introT) * 0x70).toInt().coerceIn(0, 255)
        shimmerMatrix.setScale(1f, band); shimmerMatrix.postTranslate(0f, y)
        sweepShader.setLocalMatrix(shimmerMatrix)
        sweepPaint.alpha = a; sweepPaint.shader = sweepShader
        c.drawRect(0f, y - band, width.toFloat(), y + band, sweepPaint)
    }

    private fun drawCorners(c: Canvas, r: RectF) {
        val len = min(28 * d, min(r.width(), r.height()) / 3); val rad = 14 * d
        val p = cornerPath.also { it.rewind() }
        // four rounded brackets
        p.moveTo(r.left, r.top + len); p.lineTo(r.left, r.top + rad); p.quadTo(r.left, r.top, r.left + rad, r.top); p.lineTo(r.left + len, r.top)
        p.moveTo(r.right - len, r.top); p.lineTo(r.right - rad, r.top); p.quadTo(r.right, r.top, r.right, r.top + rad); p.lineTo(r.right, r.top + len)
        p.moveTo(r.right, r.bottom - len); p.lineTo(r.right, r.bottom - rad); p.quadTo(r.right, r.bottom, r.right - rad, r.bottom); p.lineTo(r.right - len, r.bottom)
        p.moveTo(r.left + len, r.bottom); p.lineTo(r.left + rad, r.bottom); p.quadTo(r.left, r.bottom, r.left, r.bottom - rad); p.lineTo(r.left, r.bottom - len)
        glowPaint.shader = null; glowPaint.color = 0x88000000.toInt()
        c.drawPath(p, glowPaint); glowPaint.color = Color.WHITE
        c.drawPath(p, cornerPaint)
    }

    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD }
    /** A numbered dot in each area's top-left corner, the active one in the accent colour. */
    private fun drawBadges(c: Canvas) {
        val rad = 11 * d; badgeText.textSize = 13 * d
        badgeText.getFontMetrics(badgeFm)
        areas.forEachIndexed { i, a ->
            val r = toView((if (i == active) selection ?: a else a), areaTmp)
            val x = (r.left + 4 * d).coerceAtLeast(rad); val y = (r.top + 4 * d).coerceAtLeast(rad)
            badgePaint.color = if (i == active) primary else 0xB3000000.toInt()
            c.drawCircle(x, y, rad, badgePaint)
            val label = if (i < badgeLabels.size) badgeLabels[i] else (i + 1).toString()
            c.drawText(label, x, y - (badgeFm.ascent + badgeFm.descent) / 2, badgeText)
        }
    }

    private val overlayTmp = RectF()
    private fun drawOverlays(c: Canvas) {
        for (o in overlays) OverlayDraw.draw(c, o, toView(o.rect, overlayTmp), d)
    }

    // ------------------------------------------------------------------ touch
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (frame == null) return false
        return when (mode) {
            Mode.SELECT -> touchSelect(e)
            Mode.TEXT -> touchText(e)
            Mode.TRANSLATE -> { if (e.actionMasked == MotionEvent.ACTION_UP) { showOverlays = !showOverlays }; true }
        }
    }

    private fun touchSelect(e: MotionEvent): Boolean {
        val x = e.x; val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x; downY = y
                dragCorner = if (addMode) -1 else selection?.let { cornerAt(RectF(toView(it)), x, y) } ?: -1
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
                    val p = toImage(x, y); val s = selection!!; val minS = 24 * d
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
                        selection = img; fade(400, android.view.animation.OvershootInterpolator(1.2f)) { selT = it }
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

    private fun cornerAt(r: RectF, x: Float, y: Float): Int {
        val pts = listOf(r.left to r.top, r.right to r.top, r.right to r.bottom, r.left to r.bottom)
        val hit = 36 * d
        return pts.indexOfFirst { (px, py) -> hypot(px - x, py - y) < hit }
    }

    private fun codeAt(x: Float, y: Float): Code? = codes.firstOrNull { code ->
        val r = code.bounds()?.apply { inset(-8f, -8f) } ?: return@firstOrNull false
        val p = toImage(x, y); r.contains(p[0], p[1])
    }

    private fun wordAt(x: Float, y: Float, nearest: Boolean): Int {
        val p = toImage(x, y); val px = p[0]; val py = p[1]
        // Touch moves call this while dragging: test the rects directly, no RectF per word.
        for (i in words.indices) {
            val r = words[i].rect
            if (px >= r.left - 6f && px < r.right + 6f && py >= r.top - 6f && py < r.bottom + 6f) return i
        }
        if (!nearest || words.isEmpty()) return -1
        // The nearest line first (vertical distance to its box), then the nearest word on it.
        fun dist(a: Float, lo: Float, hi: Float) = if (a < lo) lo - a else if (a > hi) a - hi else 0f
        var line = -1; var best = Float.MAX_VALUE
        for (i in words.indices) {
            val r = words[i].rect
            val d = dist(py, r.top, r.bottom) * 1000 + dist(px, r.left, r.right)
            if (d < best) { best = d; line = words[i].line }
        }
        var hit = -1; best = Float.MAX_VALUE
        for (i in words.indices) {
            if (words[i].line != line) continue
            val r = words[i].rect
            val d = dist(px, r.left, r.right)
            if (d < best) { best = d; hit = i }
        }
        return hit
    }

    private fun touchText(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                dragHandle = handleAt(e.x, e.y)
                if (dragHandle != 0) {
                    removeCallbacks(longPressTick)
                    Haptics.tick(this, HapticFeedbackConstants.CLOCK_TICK)
                    onTextMoving(); return true
                }
                val had = textSel != null
                textAnchor = wordAt(e.x, e.y, false)
                textSel = if (textAnchor >= 0) textAnchor..textAnchor else null
                invalidate()
                if (textAnchor < 0) {
                    removeCallbacks(longPressTick)
                    if (had) onTextCleared()
                    codeAt(e.x, e.y)?.let { Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK); onCode(it) }
                } else {
                    // A tap snaps to the word; a rest on the text gets the long-press tick.
                    Haptics.tick(this, HapticFeedbackConstants.CONTEXT_CLICK)
                    removeCallbacks(longPressTick)
                    postDelayed(longPressTick, ViewConfiguration.getLongPressTimeout().toLong())
                    onTextMoving()
                }
            }
            MotionEvent.ACTION_MOVE -> if (dragHandle != 0) {
                // The finger is below the handle: aim at the text line just above it.
                val r = textSel ?: return true
                val i = wordAt(e.x, e.y - (handles[dragHandle - 1]?.intrinsicHeight ?: 0) * 0.8f, true)
                if (i >= 0) {
                    val next = if (dragHandle == 1) min(i, r.last)..r.last else r.first..max(i, r.first)
                    if (next != r) Haptics.segment(this)
                    textSel = next
                    invalidate(); onTextMoving()
                }
            } else if (textAnchor >= 0) {
                if (hypot(e.x - downX, e.y - downY) > ViewConfiguration.get(this.context).scaledTouchSlop) removeCallbacks(longPressTick)
                val i = wordAt(e.x, e.y, true)
                if (i >= 0) {
                    val next = min(i, textAnchor)..max(i, textAnchor)
                    if (next != textSel) Haptics.segment(this)
                    textSel = next; invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressTick)
                val r = textSel
                if (dragHandle == 0 && r != null && r.first != r.last) Haptics.tick(this, HapticFeedbackConstants.GESTURE_END)
                dragHandle = 0; textSel?.let { range -> onText(selectedText(range)) }
            }
        }
        return true
    }

    /** Clears the text selection (e.g. after an action from the selection bar). */
    fun clearTextSelection() { if (textSel != null) { textSel = null; invalidate() } }

    /** Union of the selected words, in frame coordinates (like [selection]). */
    fun textSelectionBounds(): RectF? = textSel?.let { r -> RectF(words[r.first].rect).apply { for (i in r) union(words[i].rect) } }

    fun selectAllText() { if (words.isNotEmpty()) { textSel = words.indices; invalidate(); onText(selectedText(words.indices)) } }

    private fun selectedText(r: IntRange): String {
        val sb = StringBuilder()
        for (i in r) {
            if (i > r.first) sb.append(if (words[i].line != words[i - 1].line) "\n" else " ")
            sb.append(words[i].text)
        }
        return sb.toString()
    }

}
