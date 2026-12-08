package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo

/**
 * What the app on screen reports about the vertical scroller under the middle of the screen,
 * from the accessibility tree: whether it can scroll further up or down, and an accessibility
 * scroll towards the top. Long capture uses it to stop before a swipe that would do nothing or,
 * at the top of a page, pull to refresh (reloading a web page) instead of scrolling.
 *
 * Only nodes whose bounds contain the middle of the screen are visited, so the walk is one path
 * down the tree plus overlapping siblings, not the whole window.
 */
internal object ScrollProbe {
    private const val MAX_NODES = 300

    /**
     * True when a vertical scroller under the middle of the screen can still move that way (an
     * inner list at its end hands a swipe on to the page around it), false when none can, null
     * when none reports (a game, a canvas, a page that fits).
     */
    fun canScroll(svc: AccessibilityService, up: Boolean): Boolean? {
        val chain = scrollers(svc)
        if (chain.isEmpty()) return null
        return chain.any { can(it, up) }
    }

    /**
     * Scrolls the innermost scroller that can still move up one step towards the top, with an
     * accessibility action, which never pulls to refresh. False when none can.
     */
    fun scrollTowardsTop(svc: AccessibilityService): Boolean {
        val node = scrollers(svc).firstOrNull { can(it, up = true) } ?: return false
        val action = if (AccessibilityAction.ACTION_SCROLL_UP.id in ids(node)) AccessibilityAction.ACTION_SCROLL_UP
        else AccessibilityAction.ACTION_SCROLL_BACKWARD
        return runCatching { node.performAction(action.id) }.getOrDefault(false)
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

    /**
     * The screen area of the app being captured: its active application window (one half in
     * split screen), or the whole display when the windows cannot be read.
     */
    fun appBounds(svc: AccessibilityService): Rect {
        val r = Rect()
        val apps = runCatching { svc.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } }.getOrDefault(emptyList())
        val w = apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.getBoundsInScreen(r); r.width().toLong() * r.height() }
        if (w != null) { w.getBoundsInScreen(r); if (!r.isEmpty) return r }
        val dm = svc.resources.displayMetrics
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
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

    /**
     * The vertical scrollers under the middle of the screen that are at least a third of the
     * screen tall, innermost first: the one a swipe there moves, then those it hands over to.
     * Quesel's own windows are never among them.
     */
    private fun scrollers(svc: AccessibilityService): List<AccessibilityNodeInfo> {
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return emptyList()
        if (root.packageName?.toString() == svc.packageName) return emptyList()
        val area = appBounds(svc)
        val cx = area.centerX()
        val cy = area.centerY()
        val minHeight = area.height() / 3
        val r = Rect()
        val found = ArrayList<Pair<AccessibilityNodeInfo, Int>>()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.addLast(root to 0)
        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_NODES) {
            val (node, depth) = stack.removeLast()
            visited++
            node.getBoundsInScreen(r)
            if (!r.contains(cx, cy) || !node.isVisibleToUser) continue
            if (node.isScrollable && r.height() >= minHeight && !horizontal(node)) found += node to depth
            for (i in 0 until node.childCount) runCatching { node.getChild(i) }.getOrNull()?.let { stack.addLast(it to depth + 1) }
        }
        return found.sortedByDescending { it.second }.map { it.first }
    }
}
