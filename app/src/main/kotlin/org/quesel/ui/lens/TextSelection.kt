package org.quesel.ui.lens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.google.android.material.color.MaterialColors
import org.quesel.ui.Haptics
import org.quesel.ui.LensView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Word-level text selection: the words in reading order, the selected range, the platform's
 * text-selection handles and the touch logic that changes the range. It draws inside the one
 * canvas view and owns no lifecycle.
 */
internal class TextSelection(
    private val view: View,
    private val d: Float,
    primary: Int,
    /** Maps a touch point to frame pixels (the view's inverse matrix). */
    private val toImage: (Float, Float) -> FloatArray,
    /** A tap outside the words: the activity may open a code under the finger. */
    /** A tap away from the words: true when a code chip under it took the tap. */
    private val onCodeAt: (Float, Float) -> Boolean,
) {
    var words: List<LensView.Word> = emptyList()
        set(v) {
            wordClipStale = true
            if (field.isEmpty() && v.isNotEmpty()) onFirstWords()
            // More words arriving (text found in pictures later) keep the selection: its first and
            // last word are found again in the new, re-sorted list.
            val old = field; val sel = textSel
            field = v
            if (sel != null && sel.first < old.size && sel.last < old.size) {
                val a = v.indexOfFirst { it.rect == old[sel.first].rect && it.text == old[sel.first].text }
                val b = v.indexOfFirst { it.rect == old[sel.last].rect && it.text == old[sel.last].text }
                if (a in 0..b) textSel = a..b else { textSel = null; onTextCleared() }
            }
            view.invalidate()
        }
    var textSel: IntRange? = null
        private set
    var onText: (String) -> Unit = {}
    var onTextCleared: () -> Unit = {}
    var onTextMoving: () -> Unit = {}
    var onFirstWords: () -> Unit = {}
    /** A tap on no word, with nothing selected and no code under it (Text with Translate compares). */
    var onEmptyTap: () -> Unit = {}
    private var emptyDown = false

    // Canvas washes over the frozen screenshot: literal white/alpha, the accent for the selection.
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val wordSelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (primary and 0x00FFFFFF) or 0x66000000 }
    private val wordClip = Path() // all word boxes: one frame draw, not one per word
    private var wordClipStale = true
    private var textAnchor = -1
    // The platform's own text selection handles (theme drawables), tinted with the accent colour.
    private val handles: Array<Drawable?> = view.context.obtainStyledAttributes(
        intArrayOf(android.R.attr.textSelectHandleLeft, android.R.attr.textSelectHandleRight)).let { a ->
        Array(2) { i -> a.getDrawable(i)?.mutate()?.apply { setTint(primary) } }.also { a.recycle() }
    }
    /** How far the handles hang below the selected words, in view pixels. */
    val handleHeight: Int get() = handles.maxOf { it?.intrinsicHeight ?: 0 }
    /** 0 none, 1 start handle, 2 end handle being dragged. */
    private var dragHandle = 0
    private var downX = 0f; private var downY = 0f
    private val tmp = RectF()
    private val handleFirst = RectF()
    private val handleLast = RectF()
    private val pts = FloatArray(2)
    /** A finger resting on text without moving: the system's long-press tick. */
    private val longPressTick = Runnable {
        if (textAnchor >= 0 && dragHandle == 0) Haptics.tick(view, HapticFeedbackConstants.LONG_PRESS)
    }

    /** Places the handles under the first and last selected word (hotspots as in TextView). */
    private fun layoutHandles(m: Matrix) {
        val range = textSel ?: return
        if (range.last >= words.size) return
        m.mapRect(handleFirst, words[range.first].rect)
        m.mapRect(handleLast, words[range.last].rect)
        handles[0]?.let { h -> val w = h.intrinsicWidth; val x = (handleFirst.left - w * 3 / 4).toInt()
            h.setBounds(x, handleFirst.bottom.toInt(), x + w, handleFirst.bottom.toInt() + h.intrinsicHeight) }
        handles[1]?.let { h -> val w = h.intrinsicWidth; val x = (handleLast.right - w / 4).toInt()
            h.setBounds(x, handleLast.bottom.toInt(), x + w, handleLast.bottom.toInt() + h.intrinsicHeight) }
    }

    private fun buildWordClip(m: Matrix) {
        wordClip.rewind()
        for (w in words) { m.mapRect(tmp, w.rect); wordClip.addRect(tmp.left, tmp.top, tmp.right, tmp.bottom, Path.Direction.CW) }
        wordClipStale = false
    }

    fun draw(c: Canvas, m: Matrix, frame: Bitmap, framePaint: Paint, wordsT: Float) {
        if (words.isEmpty()) return
        if (wordClipStale) buildWordClip(m)
        val n = c.save(); c.clipPath(wordClip); c.drawBitmap(frame, m, framePaint); c.restoreToCount(n)
        val range = textSel
        words.forEachIndexed { i, w ->
            m.mapRect(tmp, w.rect)
            val p = if (range != null && i in range) wordSelPaint else wordPaint
            val a0 = p.alpha; p.alpha = (a0 * wordsT).toInt()
            c.drawRoundRect(tmp, 4 * d, 4 * d, p); p.alpha = a0
        }
        if (range != null && range.last < words.size) { layoutHandles(m); handles.forEach { it?.draw(c) } }
    }

    /** Only the selected words' wash and the handles, for drawing over the translation overlays. */
    fun drawSelected(c: Canvas, m: Matrix, wordsT: Float) {
        val range = textSel ?: return
        if (range.first < 0 || range.last >= words.size) return
        for (i in range) {
            if (i !in words.indices) continue
            m.mapRect(tmp, words[i].rect)
            val a0 = wordSelPaint.alpha; wordSelPaint.alpha = (a0 * wordsT).toInt()
            c.drawRoundRect(tmp, 4 * d, 4 * d, wordSelPaint); wordSelPaint.alpha = a0
        }
        layoutHandles(m); handles.forEach { it?.draw(c) }
    }

    fun touch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; emptyDown = false
                dragHandle = handleAt(e.x, e.y)
                if (dragHandle != 0) {
                    view.removeCallbacks(longPressTick)
                    Haptics.tick(view, HapticFeedbackConstants.CLOCK_TICK)
                    onTextMoving(); return true
                }
                val had = textSel != null
                textAnchor = wordAt(e.x, e.y, false)
                textSel = if (textAnchor >= 0) textAnchor..textAnchor else null
                view.invalidate()
                if (textAnchor < 0) {
                    view.removeCallbacks(longPressTick)
                    if (had) onTextCleared()
                    emptyDown = !onCodeAt(e.x, e.y) && !had
                } else {
                    // A tap snaps to the word; a rest on the text gets the long-press tick.
                    Haptics.tick(view, HapticFeedbackConstants.CONTEXT_CLICK)
                    view.removeCallbacks(longPressTick)
                    view.postDelayed(longPressTick, ViewConfiguration.getLongPressTimeout().toLong())
                    onTextMoving()
                }
            }
            MotionEvent.ACTION_MOVE -> if (dragHandle != 0) {
                // The finger is below the handle: aim at the text line just above it.
                val r = textSel ?: return true
                val i = wordAt(e.x, e.y - (handles[dragHandle - 1]?.intrinsicHeight ?: 0) * 0.8f, true)
                if (i >= 0) {
                    val next = if (dragHandle == 1) min(i, r.last)..r.last else r.first..max(i, r.first)
                    if (next != r) Haptics.segment(view)
                    textSel = next
                    view.invalidate(); onTextMoving()
                }
            } else if (textAnchor >= 0) {
                if (hypot(e.x - downX, e.y - downY) > ViewConfiguration.get(view.context).scaledTouchSlop) view.removeCallbacks(longPressTick)
                val i = wordAt(e.x, e.y, true)
                if (i >= 0) {
                    val next = min(i, textAnchor)..max(i, textAnchor)
                    if (next != textSel) Haptics.segment(view)
                    textSel = next; view.invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(longPressTick)
                val r = textSel
                if (dragHandle == 0 && r != null && r.first != r.last) Haptics.tick(view, HapticFeedbackConstants.GESTURE_END)
                dragHandle = 0; textSel?.let { range -> onText(selectedText(range)) }
                val still = hypot(e.x - downX, e.y - downY) <= ViewConfiguration.get(view.context).scaledTouchSlop
                if (emptyDown && still && e.actionMasked == MotionEvent.ACTION_UP) onEmptyTap()
                emptyDown = false
            }
        }
        return true
    }

    private fun handleAt(x: Float, y: Float): Int {
        if (textSel == null) return 0
        val slop = 12 * d
        for (i in 0..1) handles[i]?.bounds?.let { b ->
            if (x >= b.left - slop && x <= b.right + slop && y >= b.top - slop && y <= b.bottom + slop) return i + 1
        }
        return 0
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

    /** Clears the text selection (e.g. after an action from the selection bar). */
    fun clear() { if (textSel != null) { textSel = null; view.invalidate() } }

    /** Union of the selected words, in frame coordinates (like the selection rectangle). */
    fun bounds(): RectF? {
        val r = textSel ?: return null
        if (r.first >= words.size || r.last >= words.size || r.first < 0) return null
        return RectF(words[r.first].rect).apply { for (i in r) union(words[i].rect) }
    }

    fun selectAll() {
        if (words.isEmpty()) return
        textSel = words.indices
        view.invalidate()
        onText(selectedText(words.indices))
    }

    /** The view's matrix changed: the cached clip path is in view coordinates. */
    fun onMatrixChanged() { wordClipStale = true }

    fun cancel() = view.removeCallbacks(longPressTick)

    private fun selectedText(r: IntRange): String {
        val sb = StringBuilder()
        for (i in r) {
            if (i > r.first) sb.append(if (words[i].line != words[i - 1].line) "\n" else " ")
            sb.append(words[i].text)
        }
        return sb.toString()
    }
}
