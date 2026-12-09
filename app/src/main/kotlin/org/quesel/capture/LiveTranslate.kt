package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.PaddleOcr
import org.quesel.ml.LocalOcr
import org.quesel.ml.NeedsModelException
import org.quesel.ml.Translation
import org.quesel.ml.argb
import org.quesel.ui.LensActivity
import org.quesel.ui.LensView
import org.quesel.ui.OverlayStyle
import kotlin.math.abs

/**
 * Live screen translation: it screenshots the screen, and when the picture changed meaningfully
 * it reads and translates the text on device and draws the translation over the original
 * positions in a transparent, non-touchable accessibility overlay. It stops when the user closes
 * it, when the screen turns off, when an excluded app is visible, when the service is rebound, or
 * after ten minutes. Frames and translations live in RAM only; nothing is uploaded.
 *
 * On Android 14+ only the app's window is captured, every ~1.5 s, so the translations and the
 * control stay on screen. Older versions can only capture the whole display, which means hiding
 * Quesel's windows for each shot; there a shot is taken only after the app reports a change
 * (a scroll, new content, another window), so the translations do not blink while the screen
 * stands still.
 */
class LiveTranslate(private val svc: EdgeService, private var origin: LiveControl.Origin? = null) {
    private val handler = App.main
    private val wm = svc.getSystemService(WindowManager::class.java)
    private var run = false
    private var overlay: LiveOverlayView? = null
    private var control: LiveControl? = null
    private val windowShots = android.os.Build.VERSION.SDK_INT >= 34
    /** The screen may have changed since the last shot (older Android: shots only then). */
    private var dirty = true
    /** The language picker is open: no shots, which would contain it. */
    private var paused = false
    /** A fixed source language chosen in the picker; null identifies each block. */
    private var source: String? = null
    /** The change was a scroll or a new window, worth a quick shot; plain content changes wait. */
    private var quick = false
    private var processing = false
    private var lastShotAt = 0L
    private var lastProcessed: IntArray? = null
    /** The boxes of [lastProcessed], put back when a scroll cleared them but nothing moved. */
    private var lastBlocks: List<LensView.Overlay> = emptyList()
    /** Window shots in a row that found nothing new: the timer slows down (Android 14+). */
    private var unchanged = 0
    private var next: Runnable? = null
    private var startedAt = 0L
    /** Invalidates progressive block updates when a newer frame starts. */
    private var gen = 0

    private val timeout = Runnable {
        if (run) stop("Live translation stopped after 10 minutes")
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) stop(reason = null)
        }
    }

    fun start() {
        if (run) return
        run = true
        startedAt = SystemClock.elapsedRealtime()
        val view = LiveOverlayView(svc)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            setFitInsetsTypes(0)
            // Over the status bar and the camera cutout too, so the view's origin is the screen's.
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        runCatching { wm.addView(view, lp) }.onSuccess { overlay = view }
        control = LiveControl(svc, onLanguage = { pickLanguage() }, onClose = { stop("Live translation stopped") }).also { it.show(label(), origin); origin = null }
        runCatching {
            // ACTION_SCREEN_OFF is a protected system broadcast; exported is safe and ensures delivery.
            ContextCompat.registerReceiver(svc, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_EXPORTED)
        }
        handler.postDelayed(timeout, TIMEOUT_MS)
        waitForOverlay()
    }

    private fun waitForOverlay() {
        if (!run) return
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        if (elapsed > 4000 || (LensActivity.current == null && elapsed > 250)) tick()
        else handler.postDelayed({ waitForOverlay() }, 80)
    }

    /** The open language picker, dismissed with the mode. */
    private var picker: android.app.Dialog? = null

    private fun label() = org.quesel.core.mt.MtLanguages.pairLabel(source, Prefs.targetLang)

    /** The floating bar's language picker, over the running app; shots wait while it is open. */
    private fun pickLanguage() {
        val c = control ?: return
        paused = true
        picker = org.quesel.ui.LanguagePicker.show(c.context, "local", source, overlay = true, dismissed = {
            picker = null
            paused = false
            if (run) schedule(0)
        }) { src, target ->
            if (!run) return@show
            if (target != null) Prefs.put("target_lang", target) else source = src
            control?.setLabel(label())
            // Everything on screen is translated again into the new pair.
            gen++; lastProcessed = null; dirty = true
            overlay?.blocks = emptyList()
        }
    }

    private fun tick() {
        if (!run || processing || paused) return
        if (!windowShots && !dirty) return
        if (EdgeService.instance !== svc) { stop("Live translation stopped: accessibility service restarted") ; return }
        if (svc.excludedOnScreen()) { stop("Live translation stopped: excluded app") ; return }
        val since = SystemClock.elapsedRealtime() - lastShotAt
        if (lastShotAt != 0L && since < INTERVAL_MS) { schedule(INTERVAL_MS - since) ; return }
        processing = true
        dirty = false; quick = false
        gen++
        val my = gen
        // Where the overlay view sits on screen: picture positions are moved into its coordinates.
        val loc = IntArray(2).also { overlay?.getLocationOnScreen(it) }
        if (windowShots) svc.takeAppWindowShot { bmp, bounds, code -> onShot(bmp, bounds, code, loc, my) }
        else svc.takeShot { bmp, code -> onShot(bmp, null, code, loc, my) }
    }

    /** [bounds]: the captured window on screen; null for a whole-display shot. */
    private fun onShot(bmp: android.graphics.Bitmap?, bounds: android.graphics.Rect?, code: Int, loc: IntArray, my: Int) {
            if (!run) { bmp?.recycle(); processing = false; return }
            if (bmp == null) {
                processing = false
                if (code == Shots.LOCKED) stop("Live translation stopped: the phone locked")
                else if (code == Shots.EXCLUDED) stop("Live translation stopped: excluded app")
                else if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) stop("Live translation stopped: this app blocks screenshots")
                else { dirty = true; schedule(500) }
                return
            }
            // Check before the pixel copy: the screen can change while the shot is taken.
            if (svc.excludedOnScreen()) { bmp.recycle(); processing = false; stop("Live translation stopped: excluded app"); return }
            lastShotAt = SystemClock.elapsedRealtime()
            val screen = bounds ?: wm.maximumWindowMetrics.bounds
            val map = Mapping(screen.left - loc[0].toFloat(), screen.top - loc[1].toFloat(),
                screen.width().toFloat() / bmp.width, screen.height().toFloat() / bmp.height)
            App.bg.execute {
                // Stopped (or superseded) while this frame waited for the pool: no OCR for it.
                if (!run || my != gen) { bmp.recycle(); App.ui { processing = false; schedule() }; return@execute }
                // One software copy of the GPU frame. Its signature is read row by row, so a still
                // screen (most frames) costs no second full-size pixel array.
                val sw = runCatching { if (bmp.config == android.graphics.Bitmap.Config.HARDWARE) bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else bmp }.getOrNull()
                if (sw !== bmp) bmp.recycle()
                if (sw == null) { App.ui { processing = false; schedule() }; return@execute }
                // A whole-display shot starts with the status bar, whose clock is no news.
                val sig = signature(sw, if (bounds == null) (TOP_DP * svc.resources.displayMetrics.density / map.sy).toInt() else 0)
                val changed = lastProcessed?.let { meaningful(it, sig) } ?: true
                val img = if (changed) runCatching { sw.argb() }.getOrNull() else null
                sw.recycle()
                if (changed && img == null) { App.ui { processing = false; schedule() }; return@execute }
                if (!changed) {
                    App.ui {
                        unchanged++
                        // A scroll cleared the boxes but the picture came back the same: they fit again.
                        if (run && overlay?.blocks.isNullOrEmpty()) overlay?.blocks = lastBlocks
                        processing = false; schedule()
                    }
                    return@execute
                }
                App.ui { unchanged = 0 }
                val result = runCatching { translate(img!!, map, my) }
                App.ui {
                    if (run && my == gen) {
                        result.onSuccess { blocks ->
                            lastProcessed = sig
                            lastBlocks = blocks
                            overlay?.blocks = blocks
                        }.onFailure { e ->
                            // A language without an installed model must not end the mode: leave
                            // this frame untranslated, say so once, and wait for the screen to change.
                            if (e is NeedsModelException) {
                                lastProcessed = sig
                                lastBlocks = emptyList()
                                overlay?.blocks = emptyList()
                                if (!warnedMissing) { warnedMissing = true; Toast.makeText(svc, e.message ?: "No offline translation model for this language", Toast.LENGTH_LONG).show() }
                            }
                        }
                    }
                    processing = false
                    schedule()
                }
            }
    }

    /** Picture pixels to overlay-view pixels: scale, then shift by the picture's place on screen. */
    private class Mapping(val dx: Float, val dy: Float, val sx: Float, val sy: Float)

    /** OCR and translation off the main thread; blocks are drawn as each one arrives. */
    private fun translate(img: ArgbImage, m: Mapping, my: Int): List<LensView.Overlay> {
        // Status bar text (clock, carrier) is not translated; in view coordinates, so it also
        // holds for a window shot that starts below the status bar.
        val top = TOP_DP * svc.resources.displayMetrics.density
        val lines = LocalOcr.run(img, 1280).filter { l ->
            val b = l.quad.bounds()
            l.confidence >= 0.5f && l.text.count { it.isLetter() } >= 2 && b[1] * m.sy + m.dy >= top
        }
        if (lines.isEmpty() || !run || my != gen) return emptyList()
        val blocks = PaddleOcr.groupBlocks(lines)
        val texts = blocks.map { OverlayStyle.paragraph(it.lines) }
        val templates = blocks.map { screenOverlay(OverlayStyle.overlayFor(img, it, ""), "", m) }
        val shown = arrayOfNulls<LensView.Overlay>(blocks.size)
        fun publish(i: Int, text: String) {
            val o = templates[i].with(text)
            App.ui {
                if (run && my == gen) {
                    shown[i] = o
                    overlay?.blocks = shown.filterNotNull()
                }
            }
        }
        val out = Translation.translate(texts, engine = "local", source = source, each = { i, text -> publish(i, text) })
        if (out.engine == "none") return emptyList() // already in the target language
        return blocks.indices.map { templates[it].with(out.texts[it]) }
    }

    private fun screenOverlay(o: LensView.Overlay, text: String, m: Mapping): LensView.Overlay {
        val r = o.rect
        return LensView.Overlay(RectF(r.left * m.sx + m.dx, r.top * m.sy + m.dy, r.right * m.sx + m.dx, r.bottom * m.sy + m.dy),
            text, o.bg, o.fg, o.lineH * m.sy, o.angle)
    }

    private fun LensView.Overlay.with(text: String) = LensView.Overlay(rect, text, bg, fg, lineH, angle)

    /**
     * The next shot: on Android 14+ every [INTERVAL_MS], slowing down to [IDLE_MS] while the
     * screen stays the same (any reported change brings it back); on older versions only once the
     * screen changed ([dirty]), after [delay] or the interval.
     */
    private fun schedule(delay: Long? = null) {
        if (!run || (!windowShots && !dirty && delay == null)) return
        next?.let { handler.removeCallbacks(it) }
        val gap = when {
            windowShots -> if (unchanged < 2) INTERVAL_MS else minOf(IDLE_MS, INTERVAL_MS * unchanged)
            quick -> INTERVAL_MS
            else -> CONTENT_GAP_MS
        }
        val wait = delay ?: (gap - (SystemClock.elapsedRealtime() - lastShotAt)).coerceAtLeast(150)
        next = Runnable { next = null; tick() }.also { handler.postDelayed(it, wait) }
    }

    /**
     * The app reported a change (older Android only matters: newer ones capture on a timer).
     * [settled] waits for a burst of events (a scroll, a page load) to end before the shot;
     * plain content changes (a blinking cursor, an animation) are taken at most every few seconds.
     */
    fun onChanged(settled: Boolean) {
        if (!run) return
        if (windowShots) {
            // The timer had slowed down on a still screen: back to the normal pace.
            if (unchanged < 2) return
            unchanged = 0
            if (!processing && !paused) schedule(maxOf(SETTLE_MS, INTERVAL_MS - (SystemClock.elapsedRealtime() - lastShotAt)))
            return
        }
        dirty = true
        if (settled) quick = true
        if (processing) return // the end of the running frame schedules the next one
        val since = SystemClock.elapsedRealtime() - lastShotAt
        when {
            // Each event of a burst moves the shot back, so it is taken once the burst ends.
            settled -> schedule(maxOf(SETTLE_MS, INTERVAL_MS - since))
            next != null -> Unit // a shot is already planned; steady changes must not delay it
            else -> schedule(maxOf(SETTLE_MS, CONTENT_GAP_MS - since))
        }
    }

    /**
     * The mean brightness of cells [SIG_COLS] wide and about [SIG_ROW_PX] tall, below [skipTop]
     * rows, from every second pixel: a single changed line of text changes several cells in a row,
     * which point samples could miss between them.
     */
    private fun signature(img: android.graphics.Bitmap, skipTop: Int): IntArray {
        val width = img.width; val height = img.height
        val top = skipTop.coerceIn(0, height - 1)
        val rows = ((height - top) / SIG_ROW_PX).coerceIn(1, 256)
        val out = IntArray(rows * SIG_COLS)
        val count = IntArray(out.size)
        val h = height - top
        val line = IntArray(width)
        var y = top
        while (y < height) {
            val row = ((y - top).toLong() * rows / h).toInt() * SIG_COLS
            img.getPixels(line, 0, width, 0, y, width, 1)
            var x = 0
            while (x < width) {
                val p = line[x]
                val cell = row + (x.toLong() * SIG_COLS / width).toInt()
                out[cell] += (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
                count[cell]++
                x += 2
            }
            y += 2
        }
        for (i in out.indices) if (count[i] > 0) out[i] /= count[i]
        return out
    }

    /**
     * Screenshots of a still screen are identical, so small differences count: a few cells (a new
     * line of text) mean a change, one or two (a blinking cursor) do not.
     */
    private fun meaningful(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return true
        var changed = 0
        for (i in a.indices) if (abs(a[i] - b[i]) >= 3) changed++
        return changed >= 4
    }

    /** An excluded app became visible (called from the accessibility service on a window change). */
    fun checkExcluded() {
        if (run && svc.excludedOnScreen()) stop("Live translation stopped: excluded app")
        else onChanged(settled = true)
    }

    /** The screen scrolled: old boxes are misplaced now, so hide them until the next frame. */
    fun onScroll() {
        if (!run) return
        gen++
        overlay?.blocks = emptyList()
        onChanged(settled = true)
    }

    fun hideForShot() {
        overlay?.visibility = View.INVISIBLE
        control?.hide()
    }

    fun showAfterShot() {
        if (!run) return
        overlay?.visibility = View.VISIBLE
        control?.showAgain()
    }

    private var warnedMissing = false

    fun stop(reason: String? = null) {
        if (!run) return
        run = false
        handler.removeCallbacks(timeout)
        next?.let { handler.removeCallbacks(it) }
        next = null
        overlay?.let { runCatching { wm.removeViewImmediate(it) } }
        overlay = null
        control?.destroy()
        control = null
        // The picker is a window of its own: it must not outlive the mode.
        picker?.let { runCatching { it.dismiss() } }
        picker = null
        runCatching { svc.unregisterReceiver(screenOff) }
        if (reason != null) Toast.makeText(svc, reason, Toast.LENGTH_SHORT).show()
        EdgeModes.liveFinished(svc, this)
    }

    companion object {
        private const val INTERVAL_MS = 1500L
        private const val SETTLE_MS = 450L
        private const val CONTENT_GAP_MS = 3000L
        /** The slowest pace of window shots on a still screen. */
        // Still screens: any change the app reports brings the normal pace back at once.
        private const val IDLE_MS = 15000L
        private const val SIG_COLS = 24
        private const val SIG_ROW_PX = 16
        private const val TIMEOUT_MS = 10 * 60 * 1000L
        private const val TOP_DP = 24
    }
}
