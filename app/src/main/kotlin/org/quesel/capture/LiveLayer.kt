package org.quesel.capture

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import org.quesel.Prefs
import org.quesel.core.live.Motion
import org.quesel.ui.LensView
import org.quesel.ui.OverlayDraw

/**
 * A transparent, non-touchable layer that draws translated text over the live screen. The
 * texts are already in screen pixels (live translation scales them from the screenshot), so
 * this view needs no frame and no touch handling; the app underneath keeps all its input.
 */
internal class LiveLayer(c: Context) : View(c) {
    /**
     * One text, drawn as [look] at ([x], [y]); only what is inside [shown] is drawn. The place is
     * apart from the look, so a text that only moves keeps its layout. [motion]: how its content
     * moved since it was read.
     */
    class Item(val text: LiveText, val look: LensView.Overlay, val x: Float, val y: Float, val shown: RectF?, val motion: Motion)

    /** What is on the screen of an item: its [rect] in this view, and how far it was moved since it was placed. */
    class Drawn(val item: Item, val rect: RectF, val movedX: Float, val movedY: Float)

    private var items: List<Item> = emptyList()
    /** The content of this area went on by ([x], [y]) since the texts were placed. */
    private var area: RectF? = null
    private var x = 0f; private var y = 0f

    /** What is over [gone], or everything, fades out and stays away until [back]. */
    private var away = false
    private var gone: RectF? = null
    /** Everything left, not only what is over a place that scrolls. */
    val leftAll get() = away && gone == null
    private var fadeFrom = 1f
    private var fadeAt = 0L
    /** Until when what is on the screen may differ from what was asked for: a picture taken before shows either. */
    var settledAt = 0L
        private set

    private val d = resources.displayMetrics.density
    private val r = RectF()
    private val outMs = if (Prefs.animations) org.quesel.ui.Motion.short1(c).toLong() else 0L
    private val inMs = if (Prefs.animations) org.quesel.ui.Motion.short4(c).toLong() else 0L

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Draws [v]; what is in [area] has gone on by ([x], [y]) since. */
    fun show(v: List<Item>, area: RectF? = null, x: Float = 0f, y: Float = 0f) {
        if (v.isEmpty() && items.isEmpty()) return
        val same = v.size == items.size && this.x == x && this.y == y && v.indices.all { i ->
            v[i].look === items[i].look && v[i].x == items[i].x && v[i].y == items[i].y && v[i].shown == items[i].shown
        }
        items = v; this.area = area; this.x = x; this.y = y
        if (!same) changed(0)
    }

    /** Puts what is over [area] to where its content is now. */
    fun move(area: RectF, x: Float, y: Float) {
        if (this.x == x && this.y == y && this.area == area) return
        this.area = area; this.x = x; this.y = y
        changed(0)
    }

    /** The content of [area], or of the whole screen, is moving and nobody can say where to. */
    fun leave(area: RectF?) {
        if (away) { if (gone == area || gone == null) return; gone = null; changed(outMs); return }
        fadeFrom = alphaNow(); fadeAt = SystemClock.uptimeMillis(); away = true; gone = area
        changed(outMs)
    }

    fun back() {
        if (!away) return
        fadeFrom = alphaNow(); fadeAt = SystemClock.uptimeMillis(); away = false
        changed(inMs)
    }

    private fun alphaNow(): Float {
        val ms = if (away) outMs else inMs
        val t = if (ms <= 0) 1f else ((SystemClock.uptimeMillis() - fadeAt) / ms.toFloat()).coerceIn(0f, 1f)
        return fadeFrom + ((if (away) 0f else 1f) - fadeFrom) * t
    }

    private fun changed(ms: Long) { settledAt = SystemClock.uptimeMillis() + ms + FRAMES_MS; invalidate() }

    /** What a picture of the screen shows of this layer right now. */
    fun drawn(): List<Drawn> = items.mapNotNull { i ->
        val moves = placed(i)
        if (away && leaves(r)) return@mapNotNull null
        val dx = if (moves) x else 0f; val dy = if (moves) y else 0f
        val box = RectF(r).apply { inset(-EDGE_DP * d, -EDGE_DP * d); offset(dx, dy) }
        // A slanted text covers more than its lying rectangle.
        if (i.look.angle != 0f) { val more = maxOf(box.width(), box.height()) / 2; box.set(box.centerX() - more, box.centerY() - more, box.centerX() + more, box.centerY() + more) }
        if (i.shown != null && !box.intersect(RectF(i.shown).apply { offset(dx, dy) }) || moves && area?.let { box.intersect(it) } == false) null
        else Drawn(i, box, dx, dy)
    }

    /** Puts the place of [i] into [r]; true when it moves with [area]. */
    private fun placed(i: Item): Boolean {
        r.set(i.look.rect); r.offset(i.x, i.y)
        val a = area ?: return false
        // One that is half under a bar belongs to what scrolls below it; the bar's own only touch it.
        return r.centerX() in a.left..a.right && minOf(a.bottom, r.bottom) - maxOf(a.top, r.top) > r.height() / 4
    }

    private fun leaves(place: RectF) = gone?.contains(place.centerX(), place.centerY()) != false

    override fun onDraw(canvas: Canvas) {
        val alpha = alphaNow()
        for (i in items) {
            val moves = placed(i)
            val a = if (alpha < 1f && leaves(r)) alpha else 1f
            if (a <= 0f) continue
            val saved = if (a < 1f) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (a * 255).toInt()) else canvas.save()
            if (moves) { area?.let(canvas::clipRect); canvas.translate(x, y) }
            i.shown?.let(canvas::clipRect)
            canvas.translate(i.x, i.y)
            OverlayDraw.draw(canvas, i.look, i.look.rect, d)
            canvas.restoreToCount(saved)
        }
        if (alpha > 0f && alpha < 1f || away && alpha > 0f) postInvalidateOnAnimation() else if (!away) gone = null
    }

    private companion object {
        /** A frame that was asked for is on the screen within this. */
        const val FRAMES_MS = 60L
        /** How far the background of a text reaches beyond its place, rounded up. */
        const val EDGE_DP = 4f
    }
}
