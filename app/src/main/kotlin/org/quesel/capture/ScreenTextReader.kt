package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.AppText
import org.quesel.core.ocr.BoxCounter
import org.quesel.core.ocr.LooseText
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.SecurePane
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr.VisualLine
import org.quesel.core.vision.TapTarget
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * One capture's walk of the accessibility tree, off the main thread. Text and picture nodes of
 * every app window are collected; status and navigation bar windows are skipped (their clock and
 * carrier are not app text). Nodes are recycled on API 30-32, where the platform still needs it.
 */
internal object ScreenTextReader {
    private const val WEB_VIEW = "android.webkit.WebView"
    /** A long page on a slow phone takes about this long. */
    private const val LONGEST_MS = 1000L
    private const val RETRIES = 6
    private const val RETRY_MS = 25L

    /** One walk's scratch: reused across nodes, never read after the walk returns. */
    private class Scratch {
        val bounds = Rect()
        val args = Bundle()
        val text = StringBuilder()
        var centers = FloatArray(64)
        val box = RectF()
        val probe = Region()
        val visual = VisualLine()
        val boxes = BoxCounter()
        /** The texts whose letters the app did not place. */
        val loose = ArrayList<LooseText>()
        /** One node's lines. */
        val rows = ArrayList<TextLine>()
        var retries = RETRIES
    }

    /** [wanted]: only texts at these places are read; asking an app for its letters' places is what takes time. */
    fun read(svc: AccessibilityService, frameWidth: Int, frameHeight: Int, topBar: Int, bottomBar: Int,
             wanted: ((Rect) -> Boolean)? = null, current: () -> Boolean): ScreenText.Read {
        val out = ArrayList<TextLine>()
        val found = ArrayList<RectF>()
        // Which window each line and picture came from, and every window's bounds, top first.
        val lineWindow = ArrayList<Int>(); val imageWindow = ArrayList<Int>()
        val bounds = ArrayList<SecurePane.Bounds>()
        // Apps the user excluded from the overlay keep their text to themselves in split screen too.
        val excluded = Prefs.excludedApps
        // Both settings are read once: the walk can visit thousands of nodes.
        val smartSelect = Prefs.smartSelect
        val appText = Prefs.appText
        val scratch = Scratch()
        val windows = runSafely { svc.windows }.getOrNull().orEmpty() // no windows: OCR covers the screen
        // The platform no longer needs recycling on 33+, so the wrappers are not retained there.
        val keepNodes = Build.VERSION.SDK_INT < 33
        val nodes = if (keepNodes) ArrayList<AccessibilityNodeInfo>() else null
        val deadline = SystemClock.elapsedRealtime() + LONGEST_MS
        var budget = 5000
        val covered = Region() // windows are listed top first: text under a higher window is hidden
        val wb = Rect()
        var overlaySeen = false
        try {
            for (win in windows) {
                if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                win.getBoundsInScreen(wb)
                // The status/navigation bar windows themselves: their clock and carrier are not
                // app text. An app window is never filtered, not even under a hidden system bar.
                val inBarWindow = win.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                    (wb.bottom <= topBar || wb.top >= frameHeight - bottomBar)
                // A window whose tree is unavailable is left to OCR.
                val root = if (inBarWindow) null else runSafely { win.root }.getOrNull()
                if (root != null && nodes != null) nodes += root
                // The overlay may have opened by now (it leaves the app listed, see keepAppListed): it is not on the picture.
                if (!overlaySeen && root?.packageName == svc.packageName && LensActivity.current != null) { overlaySeen = true; continue }
                val index = bounds.size
                bounds += SecurePane.Bounds(wb.left, wb.top, wb.right, wb.bottom)
                if (root != null && root.packageName?.toString() !in excluded) {
                    val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
                    while (stack.isNotEmpty() && budget-- > 0 && SystemClock.elapsedRealtime() < deadline && current()) {
                        val n = stack.removeLast()
                        if (!n.isVisibleToUser && !onlyCovered(n, frameWidth, frameHeight, scratch.bounds)) continue
                        if (smartSelect) image(n, found, covered, frameWidth, frameHeight, scratch.bounds)
                        val t = n.text
                        // A web view's own text is the page's title, which it does not show.
                        if (appText && !t.isNullOrBlank() && n.className != WEB_VIEW && !isPassword(n) && (wanted == null || wanted(scratch.bounds.also(n::getBoundsInScreen)))) {
                            lines(n, t.toString(), index, covered, out, scratch)
                        }
                        for (i in n.childCount - 1 downTo 0) {
                            // The tree can lose a child while it is read: that branch is skipped.
                            again(scratch) { runSafely { n.getChild(i) }.getOrNull() }?.let { if (nodes != null) nodes += it; stack.addLast(it) }
                        }
                    }
                }
                while (lineWindow.size < out.size) lineWindow += index
                while (imageWindow.size < found.size) imageWindow += index
                covered.op(wb, Region.Op.UNION)
                if (!current()) break
            }
            return ScreenText.Read.of(ScreenText.Read.Walk(out, lineWindow.toIntArray(), found, imageWindow.toIntArray(), bounds, scratch.loose))
        } finally {
            // Recycle failures are harmless: the platform may already have done it.
            nodes?.forEach { runSafely { it.recycle() } }
            if (Build.VERSION.SDK_INT < 33) windows.forEach { runSafely { it.recycle() } }
        }
    }

    /**
     * [ask]s the app again when it gives nothing: while the overlay's window comes up, Android
     * turns requests down for a moment. A tree that has really changed costs this a few times only.
     */
    private fun <T : Any> again(s: Scratch, ask: () -> T?): T? {
        var got = ask()
        while (got == null && s.retries > 0) { s.retries--; Thread.sleep(RETRY_MS); got = ask() }
        return got
    }

    /**
     * Android keeps the nodes it has handed out and answers with them again. An app that scrolls
     * does not always say so: rows that are long gone then come back as visible, squeezed over
     * what is on screen now. Before Android 13 only setting the service's info drops them, which
     * the main thread does, like every other change of it.
     */
    fun forgetOldTree(svc: AccessibilityService) {
        // Without an answer the read goes on with what Android remembers.
        runSafely {
            if (Build.VERSION.SDK_INT >= 33) svc.clearCache()
            else FutureTask { svc.serviceInfo?.let { svc.serviceInfo = it } }.also { App.main.post(it) }.get(200, TimeUnit.MILLISECONDS)
        }
    }

    /**
     * Whether [n], which is not visible, may only be under the overlay: Android calls everything
     * invisible that another window covers. What is scrolled away has no place on the screen, or
     * a browser says so. What is left is checked against the picture (ScreenText.Read.on).
     */
    private fun onlyCovered(n: AccessibilityNodeInfo, frameWidth: Int, frameHeight: Int, nb: Rect): Boolean {
        if (LensActivity.current == null) return false
        n.getBoundsInScreen(nb)
        return !nb.isEmpty && nb.intersects(0, 0, frameWidth, frameHeight) && !n.extras.getBoolean("AccessibilityNodeInfo.offscreen")
    }

    /**
     * Whether a node holds a password: the platform's flag, or an input type with a password
     * variation (custom and web views may set one without the accessibility flag). The variation
     * is read with its class as Android does, so a text URI (0x10) is not taken for a number
     * password.
     */
    private fun isPassword(n: AccessibilityNodeInfo): Boolean {
        if (n.isPassword) return true
        @Suppress("DEPRECATION") val type = n.inputType
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (type and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /**
     * Accessibility node for a picture. Chrome and other WebViews expose `<img>` elements as
     * `android.view.View` nodes with a content description rather than an ImageView class; both
     * are taken. Toolbar icons match too, but a tap on one is a reasonable request to select it,
     * and the smallest containing region wins.
     */
    private fun image(n: AccessibilityNodeInfo, out: MutableList<RectF>, covered: Region,
                      frameWidth: Int, frameHeight: Int, nb: Rect) {
        n.getBoundsInScreen(nb)
        if (nb.isEmpty || covered.contains(nb.centerX(), nb.centerY())) return
        val cls = n.className?.toString().orEmpty()
        val image = cls.endsWith("ImageView") ||
            (n.contentDescription != null && n.text.isNullOrBlank() && n.childCount == 0 &&
                (cls == "android.view.View" || cls.endsWith("Image")))
        if (!image) return
        val min = maxOf(frameWidth, frameHeight) * 0.025f
        if (nb.width() < min || nb.height() < min) return
        // A window-sized node is a container, not a picture: selecting it would select the screen.
        if (!TapTarget.isPicture(nb.width().toFloat(), nb.height().toFloat(), frameWidth, frameHeight)) return
        out += RectF(nb)
    }

    /** Splits one node's text into visual lines using the per-character boxes the app reports. */
    private fun lines(n: AccessibilityNodeInfo, text: String, window: Int, covered: Region, out: MutableList<TextLine>, s: Scratch) {
        val nb = s.bounds; n.getBoundsInScreen(nb)
        if (nb.isEmpty) return
        // A node wholly under a higher window is never shown: skip its per-character refresh.
        if (fullyCovered(covered, nb, s.probe)) return
        val len = minOf(text.length, 3000)
        var rects: Array<*>? = null
        // One read per node: the available-extra-data property builds its list on every call.
        val hasBoxes = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY in n.availableExtraData
        if (hasBoxes) {
            val args = s.args
            args.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
            args.putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, len)
            rects = again(s) { if (n.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, args)) characterLocations(n) else null }
        }
        // Some apps (Chrome's web content) report the whole block's box for every character:
        // that places nothing.
        rects?.let { rs ->
            val boxes = s.boxes.apply { reset(len) }
            for (i in 0 until minOf(len, rs.size)) {
                val r = rs[i] as? RectF ?: continue
                // The second half of an emoji has the box of the first.
                if (text[i].isWhitespace() || Character.isLowSurrogate(text[i])) continue
                boxes.add(r)
            }
            if (boxes.mostlyDuplicated()) rects = null
        }
        if (rects == null) {
            if (covered.contains(nb.centerX(), nb.centerY())) return
            // The picture shows where it stands (ScreenText.Read.on).
            s.loose += LooseText(if (len < text.length) "" else text, floatArrayOf(nb.left.toFloat(), nb.top.toFloat(), nb.right.toFloat(), nb.bottom.toFloat()), window)
            return
        }
        val sb = s.text
        var centers = s.centers
        var centerCount = 0
        val box = s.box
        val visualLine = s.visual
        var lastRight = 0f
        val rows = s.rows.apply { clear() }
        // A growable primitive array: one Float box per character centre was 3000 boxes per node.
        fun addCenter(x: Float) {
            if (centerCount == centers.size) centers = centers.copyOf(maxOf(16, centerCount * 2)).also { s.centers = it }
            centers[centerCount++] = x
        }
        sb.setLength(0)
        box.setEmpty()
        visualLine.reset()
        fun flush() {
            while (sb.isNotEmpty() && sb.last() == ' ') { sb.setLength(sb.length - 1); centerCount-- }
            if (sb.isNotBlank() && box.width() > 0 && box.height() > 0)
                rows += line(sb.toString(), RectF(box), FloatArray(centerCount) { (centers[it] - box.left) / box.width() })
            sb.setLength(0); centerCount = 0; box.setEmpty(); visualLine.reset()
        }
        for (i in 0 until len) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r') { flush(); continue }
            val r = rects.getOrNull(i) as? RectF
            if (ch.isWhitespace()) { if (sb.isNotEmpty()) { sb.append(' '); addCenter(r?.centerX() ?: lastRight) } ; continue }
            if (r == null || r.isEmpty || !nb.contains(r.centerX().toInt(), r.centerY().toInt()) ||
                covered.contains(r.centerX().toInt(), r.centerY().toInt())) { flush(); continue }
            // A character off the line's band, or a jump back against its script's direction,
            // starts a new (wrapped) line; right-to-left text advances leftwards.
            // A supplementary code point has one direction and one box per UTF-16 unit; only its
            // high surrogate decides the break, the low half joins the same box.
            val lowSurrogate = Character.isLowSurrogate(ch) && i > 0 && Character.isHighSurrogate(text[i - 1])
            if (!lowSurrogate) {
                val codePoint = if (Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(text[i + 1])) {
                    Character.toCodePoint(ch, text[i + 1])
                } else {
                    ch.code
                }
                if (sb.isNotEmpty() && visualLine.startsNewLine(codePoint, box.top, box.bottom, r.left, r.top, r.right, r.bottom)) flush()
                visualLine.remember(codePoint, r.left, r.right)
            }
            sb.append(ch); addCenter(r.centerX()); lastRight = r.right
            if (box.isEmpty) box.set(r) else box.union(r)
        }
        flush()
        out += AppText.whole(rows)
    }

    /** The per-character boxes of a node, exposed through the deprecated extras API on API 30-32. */
    @Suppress("DEPRECATION")
    private fun characterLocations(n: AccessibilityNodeInfo): Array<*>? =
        n.extras.getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)

    /** Whether [b] lies entirely inside the [covered] windows. */
    private fun fullyCovered(covered: Region, b: Rect, probe: Region): Boolean {
        // An empty region contains nothing (the first window is walked before anything is covered).
        if (covered.isEmpty) return false
        // The node minus the windows above it: nothing left means nothing of it shows. (The other
        // order, windows minus node, skipped a large text node under a small keyboard or dialog.)
        probe.set(b)
        probe.op(covered, Region.Op.DIFFERENCE)
        return probe.isEmpty
    }

    private fun line(text: String, b: RectF, pos: FloatArray) =
        TextLine(text, Quad(floatArrayOf(b.left, b.right, b.right, b.left), floatArrayOf(b.top, b.top, b.bottom, b.bottom)), 1f, pos)
}
