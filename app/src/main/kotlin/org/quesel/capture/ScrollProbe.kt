package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import org.quesel.App

/**
 * What the app on screen reports about the vertical scroller under the middle of the screen,
 * from the accessibility tree: whether it can scroll further up or down, and an accessibility
 * scroll towards the top. Long capture uses it to stop before a swipe that would do nothing or,
 * at the top of a page, pull to refresh (reloading a web page) instead of scrolling.
 *
 * The tree walk is a binder call per node, so it runs on [App.bg]; the answer comes back on the
 * main thread, and a capture that has stopped in the meantime ignores it.
 */
internal object ScrollProbe {
    private const val MAX_NODES = 300
    private const val MAX_MS = 1500L // a hung app must not hold the probe longer
    class Probe(val canScroll: Boolean?, val area: Rect)

    /** [after] runs on the main thread. */
    fun probe(svc: AccessibilityService, up: Boolean, after: (Probe) -> Unit) {
        App.bg.execute {
            // A tree that changes under the walk reports nothing; the capture uses a plain swipe.
            val p = runCatching {
                walk(svc) { chain, area -> Probe(if (chain.isEmpty()) null else chain.any { can(it.node, up) }, area) }
            }.getOrElse { Probe(null, displayBounds(svc)) }
            App.ui { after(p) }
        }
    }
    /** Scrolls the innermost scroller that can still move up one step towards the top. */
    fun scrollTowardsTop(svc: AccessibilityService, after: (Boolean) -> Unit) {
        App.bg.execute {
            // A failed action is reported as "did not move", which ends the walk to the top.
            val moved = runCatching {
                walk(svc) { chain, _ ->
                    val node = chain.firstOrNull { can(it.node, up = true) }?.node ?: return@walk false
                    val action = if (AccessibilityAction.ACTION_SCROLL_UP.id in ids(node)) AccessibilityAction.ACTION_SCROLL_UP
                    else AccessibilityAction.ACTION_SCROLL_BACKWARD
                    node.performAction(action.id)
                }
            }.getOrDefault(false)
            App.ui { after(moved) }
        }
    }
    private data class Scroller(val node: AccessibilityNodeInfo, val depth: Int)

    /** Runs [block] with the chain and area, recycling every node and window after it. */
    private inline fun <T> walk(svc: AccessibilityService, block: (List<Scroller>, Rect) -> T): T {
        val windows = runCatching { svc.windows }.getOrNull().orEmpty() // no windows: whole display
        val nodes = ArrayList<AccessibilityNodeInfo>()
        try {
            val area = appBounds(windows) ?: displayBounds(svc)
            // Unreadable window content reports no scroller; the caller falls back to swiping.
            val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return block(emptyList(), area)
            nodes += root
            if (root.packageName?.toString() == svc.packageName) return block(emptyList(), area)
            val cx = area.centerX()
            val cy = area.centerY()
            val minHeight = area.height() / 3
            val r = Rect()
            val found = ArrayList<Scroller>()
            val stack = ArrayDeque<Scroller>()
            stack.addLast(Scroller(root, 0))
            var visited = 0
            val deadline = SystemClock.elapsedRealtime() + MAX_MS // one binder call can still block
            while (stack.isNotEmpty() && visited < MAX_NODES && SystemClock.elapsedRealtime() < deadline) {
                val (node, depth) = stack.removeLast()
                visited++
                node.getBoundsInScreen(r)
                if (!r.contains(cx, cy) || !node.isVisibleToUser) continue
                if (node.isScrollable && r.height() >= minHeight && !horizontal(node)) found += Scroller(node, depth)
                for (i in 0 until node.childCount) {
                    // The tree can lose a child while it is read: that branch is simply skipped.
                    runCatching { node.getChild(i) }.getOrNull()?.let { nodes += it; stack.addLast(Scroller(it, depth + 1)) }
                }
            }
            return block(found.sortedByDescending { it.depth }, area)
        } finally {
            if (Build.VERSION.SDK_INT < 33) {
                nodes.forEach { runCatching { it.recycle() } }
                windows.forEach { runCatching { it.recycle() } }
            }
        }
    }

    private fun ids(node: AccessibilityNodeInfo): Set<Int> = node.actionList.mapTo(HashSet()) { it.id }

    /** Newer toolkits (Compose, Chrome, recent RecyclerView) also name the scroll direction. */
    private fun directional(node: AccessibilityNodeInfo): Boolean = ids(node).let {
        AccessibilityAction.ACTION_SCROLL_UP.id in it || AccessibilityAction.ACTION_SCROLL_DOWN.id in it
    }

    /** On a vertical scroller the directional and the backward/forward actions mean the same; either counts. */
    private fun can(node: AccessibilityNodeInfo, up: Boolean): Boolean {
        val ids = ids(node)
        return if (up) AccessibilityAction.ACTION_SCROLL_UP.id in ids || AccessibilityAction.ACTION_SCROLL_BACKWARD.id in ids
        else AccessibilityAction.ACTION_SCROLL_DOWN.id in ids || AccessibilityAction.ACTION_SCROLL_FORWARD.id in ids
    }

    /** A pager or a carousel: its forward and backward actions go sideways. */
    private fun horizontal(node: AccessibilityNodeInfo): Boolean {
        val ids = ids(node)
        val sideways = AccessibilityAction.ACTION_SCROLL_LEFT.id in ids || AccessibilityAction.ACTION_SCROLL_RIGHT.id in ids
        if (sideways && !directional(node)) return true
        val cls = node.className?.toString().orEmpty()
        if ("ViewPager" in cls || "HorizontalScrollView" in cls) return true
        val c = node.collectionInfo ?: return false
        return c.rowCount in 0..1 && c.columnCount > 1
    }

    /** The active app window (one half in split screen), from windows already read. */
    private fun appBounds(windows: List<AccessibilityWindowInfo>): Rect? {
        val r = Rect()
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val w = apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.getBoundsInScreen(r); r.width().toLong() * r.height() }
        if (w != null) { w.getBoundsInScreen(r); if (!r.isEmpty) return r }
        return null
    }

    private fun displayBounds(svc: AccessibilityService) =
        svc.resources.displayMetrics.let { Rect(0, 0, it.widthPixels, it.heightPixels) }
}
