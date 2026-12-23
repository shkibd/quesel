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
import androidx.core.graphics.withRotation
import org.quesel.ui.Haptics
import org.quesel.core.ui.WordHit
import org.quesel.ui.LensView
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Word-level text selection: the words in reading order, the selected range, the platform's
 * text-selection handles and the touch logic that changes the range. Slanted text is washed,
 * selected and dragged along its own direction. It draws inside the one canvas view and owns no
 * lifecycle.
 */
internal class TextSelection(
    private val view: View,
    private val d: Float,
    primary: Int,
    /** Maps a touch point to frame pixels (the view's inverse matrix). */
    private val toImage: (Float, Float) -> FloatArray,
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
    private val shape = WordShape(d)
    /** Where each handle hangs in the view (x, y) and how its text is turned, in radians. */
    private val spots = Array(2) { FloatArray(2) }
    private val turns = FloatArray(2)
    /** A finger resting on text without moving: the system's long-press tick. */
    private val longPressTick = Runnable {
        if (textAnchor >= 0 && dragHandle == 0) Haptics.tick(view, HapticFeedbackConstants.LONG_PRESS)
    }

    /** Places the handles under the first and last selected word (hotspots as in TextView). */
    private fun layoutHandles(m: Matrix) {
        val range = textSel ?: return
        if (range.last >= words.size) return
        for (i in 0..1) {
            val word = words[if (i == 0) range.first else range.last]
            shape.bottomCorner(word, m, start = i == 0, spots[i])
            turns[i] = word.turned?.angle ?: 0f
            val h = handles[i] ?: continue
            val w = h.intrinsicWidth
            val x = (spots[i][0] - if (i == 0) w * 3 / 4 else w / 4).toInt(); val y = spots[i][1].toInt()
            h.setBounds(x, y, x + w, y + h.intrinsicHeight)
        }
    }

    /** The handles hang from their line: turned with slanted text. */
    private fun drawHandles(c: Canvas, m: Matrix) {
        layoutHandles(m)
        for (i in 0..1) {
            val h = handles[i] ?: continue
            if (turns[i] == 0f) h.draw(c)
            else c.withRotation(Math.toDegrees(turns[i].toDouble()).toFloat(), spots[i][0], spots[i][1]) { h.draw(this) }
        }
    }

    private fun buildWordClip(m: Matrix) {
        wordClip.rewind()
        for (w in words) shape.addTo(wordClip, w, m)
        wordClipStale = false
    }

    fun draw(c: Canvas, m: Matrix, frame: Bitmap, framePaint: Paint, wordsT: Float) {
        if (words.isEmpty()) return
        if (wordClipStale) buildWordClip(m)
        val n = c.save(); c.clipPath(wordClip); c.drawBitmap(frame, m, framePaint); c.restoreToCount(n)
        val range = textSel
        words.forEachIndexed { i, w ->
            val p = if (range != null && i in range) wordSelPaint else wordPaint
            val a0 = p.alpha; p.alpha = (a0 * wordsT).toInt()
            shape.draw(c, w, m, p); p.alpha = a0
        }
        if (range != null && range.last < words.size) drawHandles(c, m)
    }

    /** Only the selected words' wash and the handles, for drawing over the translation overlays. */
    fun drawSelected(c: Canvas, m: Matrix, wordsT: Float) {
        val range = textSel ?: return
        if (range.first < 0 || range.last >= words.size) return
        for (i in range) {
            if (i !in words.indices) continue
            val a0 = wordSelPaint.alpha; wordSelPaint.alpha = (a0 * wordsT).toInt()
            shape.draw(c, words[i], m, wordSelPaint); wordSelPaint.alpha = a0
        }
        drawHandles(c, m)
    }

    /** Whether a touch at ([x], [y]) takes a handle of the selection. */
    fun onHandle(x: Float, y: Float): Boolean = handleAt(x, y) != 0

    fun onWord(x: Float, y: Float, pad: Float): Boolean = wordAt(x, y, false, pad) >= 0

    /**
     * Selects the word within [pad] frame pixels of ([x], [y]) as a finger resting on it does: moves
     * passed to [touch] extend it, and the lift there reports it. False when no word is there.
     */
    fun press(x: Float, y: Float, pad: Float, haptic: Int): Boolean {
        val i = wordAt(x, y, false, pad)
        if (i < 0) return false
        downX = x; downY = y; dragHandle = 0; emptyDown = false
        textAnchor = i; textSel = i..i
        Haptics.tick(view, haptic)
        view.invalidate(); onTextMoving()
        return true
    }

    /** The finger is off the text: the selected words are reported. */
    fun lift() { dragHandle = 0; textSel?.let { onText(selectedText(it)) } }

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
                val up = (handles[dragHandle - 1]?.intrinsicHeight ?: 0) * 0.8f; val turn = turns[dragHandle - 1]
                val i = wordAt(e.x + sin(turn) * up, e.y - cos(turn) * up, true)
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
                lift()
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
            // The touch turned back about the hotspot, to where the handle hangs upright.
            val c = cos(turns[i]); val s = sin(turns[i]); val dx = x - spots[i][0]; val dy = y - spots[i][1]
            val hx = spots[i][0] + dx * c + dy * s; val hy = spots[i][1] - dx * s + dy * c
            if (hx >= b.left - slop && hx <= b.right + slop && hy >= b.top - slop && hy <= b.bottom + slop) return i + 1
        }
        return 0
    }

    private fun wordAt(x: Float, y: Float, nearest: Boolean, pad: Float = 6f): Int {
        val p = toImage(x, y)
        return WordHit.at(words, p[0], p[1], pad, nearest, { it.box }, { it.line })
    }

    /** Clears the text selection (e.g. after an action from the selection bar). */
    fun clear() { if (textSel != null) { textSel = null; view.invalidate() } }

    /** Union of the selected words, in frame coordinates (like the selection rectangle). */
    fun bounds(): RectF? {
        val r = textSel ?: return null
        if (r.first >= words.size || r.last >= words.size || r.first < 0) return null
        return RectF(words[r.first].rect).apply { for (i in r) union(words[i].rect) }
    }

    /** What the action bar must leave visible, in the view: the selected words and the handles, wherever they hang. */
    fun area(m: Matrix): RectF? {
        val out = bounds() ?: return null
        m.mapRect(out)
        layoutHandles(m)
        for (i in 0..1) {
            val half = (handles[i]?.intrinsicHeight ?: 0) / 2f
            val x = spots[i][0] - sin(turns[i]) * half; val y = spots[i][1] + cos(turns[i]) * half
            out.union(x - half, y - half, x + half, y + half)
        }
        return out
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
