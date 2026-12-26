package org.quesel.capture

import android.graphics.Rect
import android.graphics.PointF
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.accessibility.AccessibilityNodeInfo
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.idlePool
import org.quesel.runSafely
import kotlin.math.abs

/**
 * Follows the content of a scrolling place from frame to frame by asking the app where one row of
 * it is. Apps with views of their own answer that within a frame; a web page or a game does not,
 * and then [active] is false. The asking happens on a thread of its own; everything else, the
 * callbacks included, on the main thread.
 *
 * [moved] gets the place and how far its content went since [reset]; [rested] is called once it stopped,
 * [lost] when it goes on but cannot be followed any more, or not closely enough: a text that
 * trails its place is worse than none.
 */
internal class LiveAnchor(private val svc: EdgeService, private val moved: (Rect, Float, Float) -> Unit, private val rested: () -> Unit,
                          private val lost: () -> Unit) {
    /** A row that is followed: where it was when it was last asked, and what to add to get how far the content went. */
    private class Row(val node: AccessibilityNodeInfo, val at: Rect) {
        /** Which entry of the list it shows: a list uses the views that left it for others that come in. */
        val entry = entryOf(node)
    }
    private class Sample(val at: Long, val x: Float, val y: Float)

    /** Written on the follow thread, read on both. */
    @Volatile private var list: AccessibilityNodeInfo? = null
    @Volatile private var row: Row? = null
    @Volatile var area: Rect? = null
        private set
    /** How far the content went since the row was first seen, all rows after one another. */
    private var x = 0f; private var y = 0f
    private var baseX = 0f; private var baseY = 0f
    /** Where the content was from when on. */
    private val past = ArrayDeque<Sample>().apply { add(Sample(0, 0f, 0f)) }
    private var askedAt = 0L
    /** How far it may be from where it was told to be, in pixels. */
    private val close = CLOSE_DP * svc.resources.displayMetrics.density
    private var until = 0L
    private var asking = false
    private var ticking = false
    private var stillFor = 0
    private var closed = false

    /** Since when [row] is followed without a gap, and the time of the picture the texts were placed on. */
    @Volatile private var since = Long.MAX_VALUE
    private var placedAt = 0L

    /** The content was followed ever since the texts were placed: where they belong is known. */
    val active: Boolean get() = row != null && placedAt >= since
    /** It is moving right now. */
    var moving = false
        private set
    /** It went too fast to be followed closely; where it is, is still known. */
    var hasty = false
        private set
    /** How far the content went since [reset]. */
    val wentX: Float get() = x - baseX
    val wentY: Float get() = y - baseY

    /** Looks for a row to follow in [scroller], or in the largest scrolling place of the app in front. */
    fun find(scroller: AccessibilityNodeInfo? = null) {
        if (closed || !tasks.compareAndSet(false, true)) { scroller?.let(::recycle); return }
        pool.execute {
            val t0 = SystemClock.elapsedRealtime()
            runSafely { search(scroller) }.onFailure { drop() } // the app went away meanwhile: nothing to follow
            tasks.set(false)
            if (BuildConfig.DEBUG) Log.d("Quesel", "live: ${if (row != null) "follows a row of ${list?.className} at ${row?.at}" else "nothing to follow"}, looked for ${SystemClock.elapsedRealtime() - t0} ms")
        }
    }
    private val tasks = java.util.concurrent.atomic.AtomicBoolean()

    private fun search(scroller: AccessibilityNodeInfo?) {
        val found = scroller ?: largest() ?: return drop()
        // A page's places are only told anew once it rests.
        if (found.className?.contains("WebView") == true) { recycle(found); return drop() }
        val at = Rect().also(found::getBoundsInScreen)
        val r = rowIn(found, at)
        val before = list
        list = found; area = at; row = r; since = SystemClock.uptimeMillis()
        if (before !== found) before?.let(::recycle)
    }

    private fun drop() { row = null; area = null; list?.let(::recycle); list = null }

    /** The largest place that scrolls in the app in front; the innermost when they lie in one another. */
    private fun largest(): AccessibilityNodeInfo? {
        val root = svc.rootInActiveWindow ?: return null
        if (root.packageName == svc.packageName) { recycle(root); return null }
        val r = Rect()
        root.getBoundsInScreen(r)
        val least = r.width().toLong() * r.height() / LEAST_PART
        var best: AccessibilityNodeInfo? = null; var size = least
        val queue = ArrayDeque(listOf(root)); var budget = NODES
        while (queue.isNotEmpty() && budget-- > 0) {
            val n = queue.removeFirst()
            n.getBoundsInScreen(r)
            val here = r.width().toLong() * r.height()
            if (!n.isVisibleToUser || here < least) { recycle(n); continue }
            val web = n.className?.contains("WebView") == true
            if (!web) for (i in 0 until n.childCount) n.getChild(i)?.let(queue::addLast)
            if ((n.isScrollable || web) && here >= size * INNER) { best?.let(::recycle); best = n; size = here } else recycle(n)
        }
        queue.forEach(::recycle)
        return best
    }

    /** A child that is wholly inside [at] and nearest to its middle: the bounds of one that is cut off do not tell where it is. */
    private fun rowIn(parent: AccessibilityNodeInfo, at: Rect, depth: Int = 0): Row? {
        val b = Rect()
        var best: Row? = null; var off = Int.MAX_VALUE
        val large = ArrayList<AccessibilityNodeInfo>()
        for (i in 0 until minOf(parent.childCount, CHILDREN)) {
            val n = parent.getChild(i) ?: continue
            n.getBoundsInScreen(b)
            if (b.isEmpty || !Rect.intersects(b, at)) { recycle(n); continue }
            if (whole(b, at)) {
                val d = abs(b.centerY() - at.centerY()) + abs(b.centerX() - at.centerX())
                if (d < off) { best?.let { recycle(it.node) }; off = d; best = Row(n, Rect(b)) } else recycle(n)
            } else large += n
        }
        if (best == null && depth < DEPTH) for (n in large) { best = rowIn(n, at, depth + 1); if (best != null) break }
        large.forEach(::recycle)
        return best
    }

    /** Whether both of a row's ends, up and down or left and right, are clear of the edge of [at]. */
    private fun whole(b: Rect, at: Rect) = b.top > at.top && b.bottom < at.bottom && b.left >= at.left && b.right <= at.right && b.height() > 0

    /** The screen was touched, or something moves: watches it for a while. */
    fun watch() {
        if (closed || row == null) return
        until = SystemClock.uptimeMillis() + WATCH_MS
        if (!ticking) { ticking = true; stillFor = 0; Choreographer.getInstance().postFrameCallback(tick) }
    }

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (closed || row == null || SystemClock.uptimeMillis() > until) { ticking = false; end(); return }
            Choreographer.getInstance().postFrameCallback(this)
            if (asking) return
            asking = true; askedAt = SystemClock.uptimeMillis()
            pool.execute {
                val step = runSafely { ask() }.getOrNull()
                val at = SystemClock.uptimeMillis()
                App.ui { asking = false; if (!closed) took(step, at) }
            }
        }
    }

    /** How far the row went since the last time; null when it cannot be followed any more. */
    private fun ask(): PointF? {
        val r = row ?: return null; val a = area ?: return null
        val step = r.step(a) ?: return null
        // Near the edge the next row takes over before this one is cut off.
        val edge = a.height() / 6
        if (step.y < 0 && r.at.top < a.top + edge || step.y > 0 && r.at.bottom > a.bottom - edge) {
            val next = list?.takeIf { it.refresh() }?.let { rowIn(it, a) }
            if (next != null && !next.at.isEmpty) {
                // Looking for it took a while: both are asked again, one right after the other.
                val more = r.step(a)
                if (more == null || !next.node.refresh()) { recycle(next.node); return null }
                next.node.getBoundsInScreen(next.at)
                step.offset(more.x, more.y)
                recycle(r.node); row = next
            }
        }
        return step
    }

    /** What the row's place says; null when it is gone, cut off on both ends, or shows something else now. */
    private fun Row.step(a: Rect): PointF? {
        if (!node.refresh()) return null
        val now = Rect().also(node::getBoundsInScreen)
        if (now.isEmpty || now.width() != at.width() || entryOf(node) != entry) return null
        val y = when {
            now.height() == at.height() -> now.top - at.top
            // The end that is not at the edge still tells.
            now.top <= a.top && now.bottom < a.bottom -> now.bottom - at.bottom
            now.bottom >= a.bottom && now.top > a.top -> now.top - at.top
            else -> return null
        }
        val x = now.left - at.left
        at.offset(x, y) // as a whole, also what is cut off
        return PointF(x.toFloat(), y.toFloat())
    }

    private fun took(step: PointF?, at: Long) {
        if (step == null) {
            if (BuildConfig.DEBUG) Log.d("Quesel", "live: lost the row")
            until = 0; row = null; moving = false; hasty = false
            lost()
            return
        }
        val late = at - askedAt
        if (step.x == 0f && step.y == 0f) {
            if (moving && ++stillFor >= STILL_FRAMES && at - movedAt >= STILL_MS) end() else if (moving) tell(0f, 0f)
            return
        }
        x += step.x; y += step.y
        past += Sample(at, x, y); if (past.size > PAST) past.removeFirst()
        stillFor = 0; moving = true; until = at + WATCH_MS
        // By the time the texts are drawn there, the content is further by what it does in the meantime.
        val speed = maxOf(abs(step.x), abs(step.y)) / (at - movedAt).coerceIn(FRAME_MS, 4 * FRAME_MS)
        movedAt = at
        if (!hasty && (!active || speed * (late + FRAME_MS) > close)) { hasty = true; if (BuildConfig.DEBUG) Log.d("Quesel", "live: too fast, $speed px/ms, answer after $late ms"); lost() }
        tell(step.x, step.y)
    }
    private var movedAt = 0L

    private fun tell(aheadX: Float, aheadY: Float) { area?.let { moved(it, wentX + aheadX, wentY + aheadY) } }

    private fun end() { if (moving) { moving = false; tell(0f, 0f); rested(); hasty = false } }

    /** The texts were placed on a picture taken [at] that time. */
    fun reset(at: Long) {
        val s = past.lastOrNull { it.at <= at } ?: past.first()
        baseX = s.x; baseY = s.y; placedAt = at
    }

    /** Another app or page: what was followed is gone. */
    fun clear() { until = 0; moving = false; hasty = false; past.clear(); past += Sample(0, 0f, 0f); x = 0f; y = 0f; baseX = 0f; baseY = 0f; pool.execute { runSafely { drop() } } } // the nodes belong to the pool

    fun close() { closed = true; clear() }

    private companion object {
        val pool = idlePool("live-follow", 1)
        const val WATCH_MS = 900L
        /** So many frames in one place: it stopped. */
        const val STILL_FRAMES = 4
        /** And for so long: a slow phone drops a few frames in the middle of a scroll. */
        const val STILL_MS = 150L
        const val FRAME_MS = 16L
        const val CLOSE_DP = 6f
        const val PAST = 120
        const val NODES = 300
        const val CHILDREN = 60
        const val DEPTH = 3
        fun entryOf(n: AccessibilityNodeInfo) = n.collectionItemInfo?.let { it.rowIndex to it.columnIndex }
        const val LEAST_PART = 5
        /** One place in another counts as the better one when it is nearly as large. */
        const val INNER = 0.6f
    }
}
