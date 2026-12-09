package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import org.quesel.core.vision.TapTarget
import java.util.concurrent.CompletableFuture

/**
 * The text the apps on screen already know, read from the accessibility tree at the moment of
 * capture ("Use the apps' own text"). Exact characters and positions in a few tens of
 * milliseconds, where reading the pixels takes a second or more; text inside pictures, canvases
 * and games is not there and is still read with OCR (see [merge]). Nothing is kept or sent.
 *
 * Lines come out in screen pixels, the same space as the screenshot, in the same [TextLine]
 * shape the OCR produces, so text selection, copying and translation use them unchanged.
 */
object ScreenText {
    @Volatile private var pending: CompletableFuture<Read>? = null
    @Volatile private var startedAt = 0L

    /** What one capture's read found: the apps' text lines and picture nodes, in screen pixels. */
    class Read(val lines: List<TextLine>, val images: List<RectF>) {
        /** Smallest picture containing the point, or null. */
        fun imageAt(x: Float, y: Float): RectF? = images.filter { it.contains(x, y) }.minByOrNull { it.width() * it.height() }
    }

    /** Starts reading what is on screen now; called together with the screenshot. */
    fun start(svc: AccessibilityService) {
        if (!Prefs.appText && !Prefs.smartSelect) { pending = null; return }
        val windows = runCatching { svc.windows }.getOrNull().orEmpty()
        val metrics = svc.resources.displayMetrics
        val f = CompletableFuture<Read>()
        pending = f; startedAt = SystemClock.elapsedRealtime()
        App.io.execute {
            val t0 = SystemClock.elapsedRealtime()
            val r = runCatching { read(windows, metrics.widthPixels, metrics.heightPixels) }.getOrElse { Read(emptyList(), emptyList()) }
            Shot.mark("app text ${r.lines.size} lines, ${r.images.size} images in ${SystemClock.elapsedRealtime() - t0} ms")
            f.complete(r)
        }
    }

    /** Drops the read of a capture that failed or was cancelled: nothing will take it. */
    fun clear() { pending = null }

    /** The read started for the current capture, now owned by the caller (null if none). */
    fun take(): CompletableFuture<Read>? {
        val f = pending; pending = null
        return f?.takeIf { SystemClock.elapsedRealtime() - startedAt < 10_000 }
    }

    private fun read(windows: List<AccessibilityWindowInfo>, frameWidth: Int, frameHeight: Int): Read {
        val out = ArrayList<TextLine>()
        val found = ArrayList<RectF>()
        val deadline = SystemClock.elapsedRealtime() + 600
        var budget = 5000
        val covered = Region() // windows are listed top first: text under a higher window is hidden
        val wb = Rect()
        for (win in windows) {
            if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            val root = win.root
            if (root != null) {
                val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
                while (stack.isNotEmpty() && budget-- > 0 && SystemClock.elapsedRealtime() < deadline) {
                    val n = stack.removeLast()
                    if (!n.isVisibleToUser) continue
                    if (Prefs.smartSelect) image(n, found, covered, frameWidth, frameHeight)
                    val t = n.text
                    if (Prefs.appText && !t.isNullOrBlank() && !n.isPassword) lines(n, t.toString(), covered, maxOf(frameWidth, frameHeight), out)
                    for (i in n.childCount - 1 downTo 0) n.getChild(i)?.let(stack::add)
                }
            }
            win.getBoundsInScreen(wb); covered.op(wb, Region.Op.UNION)
        }
        return Read(dedupe(out), found)
    }

    /**
     * Accessibility node for a picture. Chrome and other WebViews expose `<img>` elements as
     * `android.view.View` nodes with a content description rather than an ImageView class; both
     * are taken. Toolbar icons match too, but a tap on one is a reasonable request to select it,
     * and the smallest containing region wins.
     */
    private fun image(n: AccessibilityNodeInfo, out: MutableList<RectF>, covered: Region, frameWidth: Int, frameHeight: Int) {
        val nb = Rect(); n.getBoundsInScreen(nb)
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
    private fun lines(n: AccessibilityNodeInfo, text: String, covered: Region, screen: Int, out: MutableList<TextLine>) {
        val nb = Rect(); n.getBoundsInScreen(nb)
        if (nb.isEmpty) return
        val len = minOf(text.length, 3000)
        var rects: Array<*>? = null
        if (AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY in n.availableExtraData) {
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, 0)
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, len)
            }
            if (n.refreshWithExtraData(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, args))
                @Suppress("DEPRECATION") rects = n.extras.getParcelableArray(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY)
        }
        // Some apps (Chrome's web content) report the whole block's box for every character:
        // that places nothing, so such text is left to OCR like a picture.
        rects?.let { rs ->
            val boxes = rs.take(len).filterIndexed { i, r -> r is RectF && !text[i].isWhitespace() }
            if (boxes.size >= 2 && boxes.distinct().size * 3 < boxes.size) rects = null
        }
        if (rects == null) {
            if (AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY in n.availableExtraData) return
            // No character boxes: only a short single line can be placed (spread over the node).
            val t = text.trim()
            if ('\n' in t || nb.height() > screen * 0.04f || covered.contains(nb.centerX(), nb.centerY())) return
            val pos = FloatArray(t.length) { (it + 0.5f) / t.length }
            out += line(t, RectF(nb), pos)
            return
        }
        val sb = StringBuilder(); val centers = ArrayList<Float>(); val box = RectF(); var lastRight = 0f
        fun flush() {
            while (sb.isNotEmpty() && sb.last() == ' ') { sb.setLength(sb.length - 1); centers.removeAt(centers.size - 1) }
            if (sb.isNotBlank() && box.width() > 0 && box.height() > 0)
                out += line(sb.toString(), RectF(box), FloatArray(centers.size) { (centers[it] - box.left) / box.width() })
            sb.setLength(0); centers.clear(); box.setEmpty()
        }
        for (i in 0 until len) {
            val ch = text[i]
            if (ch == '\n' || ch == '\r') { flush(); continue }
            val r = rects.getOrNull(i) as? RectF
            if (ch.isWhitespace()) { if (sb.isNotEmpty()) { sb.append(' '); centers += r?.centerX() ?: lastRight } ; continue }
            if (r == null || r.isEmpty || !nb.contains(r.centerX().toInt(), r.centerY().toInt()) ||
                covered.contains(r.centerX().toInt(), r.centerY().toInt())) { flush(); continue }
            // A character left of the previous one or off its band starts a new (wrapped) line.
            if (sb.isNotEmpty() && (r.centerY() !in box.top..box.bottom || r.left < lastRight - r.height())) flush()
            sb.append(ch); centers += r.centerX(); lastRight = r.right
            if (box.isEmpty) box.set(r) else box.union(r)
        }
        flush()
    }

    private fun line(text: String, b: RectF, pos: FloatArray) =
        TextLine(text, Quad(floatArrayOf(b.left, b.right, b.right, b.left), floatArrayOf(b.top, b.top, b.bottom, b.bottom)), 1f, pos)

    /** A container and its children can both report the same text: keep the longest copy. */
    private fun dedupe(lines: List<TextLine>): List<TextLine> {
        val kept = ArrayList<TextLine>()
        for (l in lines.sortedByDescending { it.text.length }) if (kept.none { covers(it, l, 0.7f) }) kept += l
        return kept.sortedWith(compareBy({ it.quad.bounds()[1] }, { it.quad.bounds()[0] }))
    }

    /** Whether [a]'s box covers at least [frac] of [b]'s. */
    fun covers(a: TextLine, b: TextLine, frac: Float) = covers(a.quad.bounds(), b.quad.bounds(), frac)

    /** Whether the app's own text already covers this detected box (as [merge] decides): no need to read it. */
    fun covered(app: List<TextLine>, box: Quad): Boolean { val q = box.bounds(); return app.any { covers(it.quad.bounds(), q, 0.4f) } }

    private fun covers(p: FloatArray, q: FloatArray, frac: Float): Boolean {
        val w = minOf(p[2], q[2]) - maxOf(p[0], q[0]); val h = minOf(p[3], q[3]) - maxOf(p[1], q[1])
        if (w <= 0 || h <= 0) return false
        return w * h >= frac * (q[2] - q[0]) * (q[3] - q[1])
    }

    /** The apps' own lines plus the OCR lines over places they do not cover (pictures). */
    fun merge(app: List<TextLine>, ocr: List<TextLine>): List<TextLine> =
        if (app.isEmpty()) ocr else app + ocr.filter { o -> app.none { covers(it, o, 0.4f) } }
}
