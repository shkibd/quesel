package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.AppText
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.LooseText
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.SecurePane
import org.quesel.core.ocr.TextFit
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr.TextRows
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture

/**
 * The text the apps on screen already know, read from the accessibility tree at the moment of
 * capture ("Use the apps' own text"). Exact characters and positions in a few tens of
 * milliseconds, where reading the pixels takes a second or more; text inside pictures, canvases
 * and games is not there and is still read with OCR (see [merge]). Nothing is sent anywhere; the
 * lines live in memory only.
 *
 * Lines come out in screen pixels, the same space as the screenshot, in the same [TextLine]
 * shape the OCR produces, so text selection, copying and translation use them unchanged.
 */
object ScreenText {
    /**
     * One read. A read that no overlay has taken yet may be superseded by a newer start or a
     * clear; a read that was taken belongs to an open overlay and must always finish in full.
     */
    private class Pending {
        val future = CompletableFuture<Read>()
        @Volatile var cancelled = false
    }

    @Volatile private var pending: Pending? = null
    @Volatile private var startedAt = 0L

    /**
     * What one capture's read found: the apps' text lines and picture nodes, in screen pixels.
     * It keeps which window each came from, so the text of a window the screenshot shows blacked
     * out can be dropped ([without]).
     */
    class Read private constructor(private val walk: Walk) {
        /** The raw walk: [lineWindow] and [imageWindow] index [windows], which is top window first. */
        internal class Walk(val lines: List<TextLine>, val lineWindow: IntArray, val images: List<RectF>,
                            val imageWindow: IntArray, val windows: List<SecurePane.Bounds>, val loose: List<LooseText>)

        val lines: List<TextLine> = TextRows.join(AppText.dedupe(walk.lines))
        /** [lines] without paragraphs that are only partly there: those are for OCR. */
        val solid: List<TextLine> by lazy { AppText.solid(lines, walk.loose.map { it.box }) }
        val images: List<RectF> get() = walk.images
        val isEmpty: Boolean get() = lines.isEmpty() && images.isEmpty() && walk.loose.isEmpty()
        /** Every window the walk saw, top first, including those it read nothing from. */
        val windows: List<SecurePane.Bounds> get() = walk.windows

        /** Smallest picture containing the point, or null. */
        fun imageAt(x: Float, y: Float): RectF? = images.filter { it.contains(x, y) }.minByOrNull { it.width() * it.height() }

        /** This read with only what came from windows at [bounds]. */
        fun only(bounds: android.graphics.Rect): Read = without(windows.indices.filterTo(HashSet()) { i ->
            windows[i].let { it.left != bounds.left || it.top != bounds.top || it.right != bounds.right || it.bottom != bounds.bottom }
        })

        /** This read without what came from the windows at [drop]. */
        fun without(drop: Set<Int>): Read {
            if (drop.isEmpty()) return this
            val keepLines = walk.lines.indices.filter { walk.lineWindow[it] !in drop }
            val keepImages = walk.images.indices.filter { walk.imageWindow[it] !in drop }
            return Read(Walk(keepLines.map { walk.lines[it] }, IntArray(keepLines.size) { walk.lineWindow[keepLines[it]] },
                keepImages.map { walk.images[it] }, IntArray(keepImages.size) { walk.imageWindow[keepImages[it]] }, walk.windows, walk.loose.filter { it.window !in drop }))
        }

        /**
         * This read checked against the picture [img] of the same moment: without the lines that
         * are not on it, and with the texts the app gave no places for, where they are found.
         * Screen x is at x * [kx] + [dx] in the picture, and y alike. Off the main thread.
         */
        fun on(img: ArgbImage, kx: Float = 1f, ky: Float = 1f, dx: Float = 0f, dy: Float = 0f): Read {
            fun moved(l: TextLine, kx: Float, ky: Float, dx: Float, dy: Float) =
                TextLine(l.text, Quad(FloatArray(4) { l.quad.xs[it] * kx + dx }, FloatArray(4) { l.quad.ys[it] * ky + dy }), l.confidence, l.charPos, l.paragraph)
            val there = walk.lines.indices.filter { TextFit.shows(moved(walk.lines[it], kx, ky, dx, dy), img) }
            val paint = Paint().apply { textSize = MEASURED }
            val loose = walk.loose.map { t -> LooseText(t.text, t.box.let { floatArrayOf(it[0] * kx + dx, it[1] * ky + dy, it[2] * kx + dx, it[3] * ky + dy) }, t.window) }
            val placed = TextFit.placeAll(loose, img) { paint.measureText(it) / MEASURED }
            val left = walk.loose.indices.filter { loose[it].box in placed.left }.map { walk.loose[it] }
            return Read(Walk(there.map { walk.lines[it] } + placed.lines.map { moved(it, 1 / kx, 1 / ky, -dx / kx, -dy / ky) },
                IntArray(there.size + placed.lines.size) { if (it < there.size) walk.lineWindow[there[it]] else placed.windows[it - there.size] },
                walk.images, walk.imageWindow, walk.windows, left))
        }

        companion object {
            /** Text is measured in this size, where the font's own rounding does not show. */
            private const val MEASURED = 100f
            internal fun of(walk: Walk) = Read(walk)
            val EMPTY = Read(Walk(emptyList(), IntArray(0), emptyList(), IntArray(0), emptyList(), emptyList()))
        }
    }

    /** Starts reading what is on screen now; called together with the screenshot. */
    fun start(svc: AccessibilityService) {
        if (!Prefs.appText && !Prefs.smartSelect) { clear(); return }
        val metrics = svc.resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        // WindowManager and its metrics are read here, on the main thread; the walk only gets values.
        val (topBar, bottomBar) = systemBarInsets(svc)
        val p = Pending()
        // Only an untaken read is superseded: a taken one is being used by an open overlay.
        pending?.cancelled = true
        pending = p
        startedAt = SystemClock.elapsedRealtime()
        // The whole walk is binder calls: never on the main thread.
        App.io.execute {
            val t0 = SystemClock.elapsedRealtime()
            // Before the wait: the overlay opens meanwhile, and once it covers the app Android no longer lists it.
            ScreenTextReader.forgetOldTree(svc)
            val r = if (!LauncherHold.awaitApp(svc)) Read.EMPTY else runCatching { ScreenTextReader.read(svc, width, height, topBar, bottomBar) { !p.cancelled } }
                .getOrElse { Read.EMPTY } // a failed read only means OCR runs
            Shot.mark("app text ${r.lines.size} lines, ${r.images.size} images in ${SystemClock.elapsedRealtime() - t0} ms")
            if (p.cancelled) p.future.completeExceptionally(CancellationException("screen text read superseded"))
            else p.future.complete(r)
        }
    }

    /** Drops the read of a capture that failed or was cancelled: nothing will take it. */
    fun clear() {
        pending?.cancelled = true
        pending = null
    }

    /** The read started for the current capture, now owned by the caller (null if none). */
    fun take(): CompletableFuture<Read>? {
        val p = pending ?: return null
        pending = null
        if (SystemClock.elapsedRealtime() - startedAt >= 10_000) {
            p.cancelled = true
            return null
        }
        return p.future
    }

    /** Whether [a]'s box covers at least [frac] of [b]'s. */
    fun covers(a: TextLine, b: TextLine, frac: Float) = AppText.covers(a, b, frac)

    /** Whether the app's own text already covers this detected box (as [merge] decides): no need to read it. */
    fun covered(app: List<TextLine>, box: Quad) = AppText.covered(app, box)

    /** The apps' own lines plus the OCR lines over places they do not cover (pictures). */
    fun merge(app: List<TextLine>, ocr: List<TextLine>) = AppText.merge(app, ocr)
}
