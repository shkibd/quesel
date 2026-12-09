package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Paragraphs
import org.quesel.core.ocr.ScreenSignature
import org.quesel.core.ocr.TextLayout
import org.quesel.ml.LocalOcr
import org.quesel.ml.NeedsModelException
import org.quesel.ml.argb
import org.quesel.net.Translation
import org.quesel.ui.LensActivity
import org.quesel.ui.LensView
import org.quesel.ui.OverlayStyle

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
    private val wait = OverlayWait(handler)
    private val wm = svc.getSystemService(WindowManager::class.java)
    /** Read from [App.bg] tasks; written on the main thread. */
    @Volatile private var run = false
    private var overlay: LiveOverlayView? = null
    private var control: LiveControl? = null
    private val windowShots = android.os.Build.VERSION.SDK_INT >= 34
    /** The screen may have changed since the last shot (older Android: shots only then). */
    private var dirty = true
    /** The language picker is open: no shots, which would contain it. */
    private var paused = false
    /** A fixed source language chosen in the picker; null identifies each block. */
    @Volatile private var source: String? = null
    /** The change was a scroll or a new window, worth a quick shot; plain content changes wait. */
    private var quick = false
    private var processing = false
    private var lastShotAt = 0L
    /** Read from [App.bg] to compare the next frame; written on the main thread. */
    @Volatile private var lastProcessed: IntArray? = null
    /** The boxes of [lastProcessed], put back when a scroll cleared them but nothing moved. */
    private var lastBlocks: List<LensView.Overlay> = emptyList()
    /** Window shots in a row that found nothing new: the timer slows down (Android 14+). */
    private var unchanged = 0
    private var next: Runnable? = null
    private var startedAt = 0L
    /** Invalidates progressive block updates when a newer frame starts; read from [App.bg]. */
    @Volatile private var gen = 0

    private val timeout = Runnable {
        if (run) stop(svc.getString(R.string.ov_live_stopped_timeout))
    }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) stop(reason = null)
        }
    }

    /** Starts the mode; false when its overlay or control could not be shown, so it must not run unseen. */
    fun start(): Boolean {
        if (run) return true
        val view = LiveOverlayView(svc)
        val lp = OverlayWindow.params(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            touchable = false, gravity = Gravity.TOP or Gravity.START,
        )
        if (logged("live translation overlay") { wm.addView(view, lp) }.isFailure) {
            releaseOrigin()
            return false
        }
        overlay = view
        val c = LiveControl(svc, onLanguage = { pickLanguage() }, onClose = { stop(svc.getString(R.string.ov_live_stopped)) })
        control = c
        val from = origin
        origin = null
        if (!c.show(label(), from)) {
            logged("live translation overlay") { wm.removeViewImmediate(view) }
            overlay = null
            c.destroy(); control = null
            return false
        }
        run = true
        startedAt = SystemClock.elapsedRealtime()
        // A receiver that cannot be registered costs the screen-off stop, so it is logged.
        logged("live translation screen-off receiver") {
            // ACTION_SCREEN_OFF is a protected system broadcast; exported is safe and ensures delivery.
            ContextCompat.registerReceiver(svc, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_EXPORTED)
        }
        handler.postDelayed(timeout, TIMEOUT_MS)
        wait.start { if (run) tick() }
        return true
    }

    /** The island picture belongs to a mode that will not start; the overlay keeps its UI. */
    private fun releaseOrigin() = origin?.let { o ->
        o.shown = null; o.picture?.recycle()
    }.also { origin = null }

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
        if (EdgeService.instance !== svc) { stop(svc.getString(R.string.ov_live_stopped_restarted)) ; return }
        if (svc.excludedOnScreen()) { stop(svc.getString(R.string.ov_live_stopped_excluded)) ; return }
        val since = SystemClock.elapsedRealtime() - lastShotAt
        if (lastShotAt != 0L && since < INTERVAL_MS) { schedule(INTERVAL_MS - since) ; return }
        processing = true
        dirty = false; quick = false
        gen++
        val my = gen
        val src = source
        // Where the overlay view sits on screen: picture positions are moved into its coordinates.
        val loc = IntArray(2).also { overlay?.getLocationOnScreen(it) }
        if (windowShots) svc.takeAppWindowShot { bmp, bounds, code -> onShot(bmp, bounds, code, loc, my, src) }
        else svc.takeShot { bmp, code -> onShot(bmp, null, code, loc, my, src) }
    }

    /** [bounds]: the captured window on screen; null for a whole-display shot. */
    private fun onShot(bmp: android.graphics.Bitmap?, bounds: android.graphics.Rect?, code: Int, loc: IntArray, my: Int, src: String?) {
            if (!run) { bmp?.recycle(); processing = false; return }
            if (bmp == null) {
                processing = false
                if (code == Shots.LOCKED) stop(svc.getString(R.string.ov_live_stopped_locked))
                else if (code == Shots.EXCLUDED) stop(svc.getString(R.string.ov_live_stopped_excluded))
                else if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) stop(svc.getString(R.string.ov_live_stopped_secure))
                else { dirty = true; schedule(500) }
                return
            }
            // Check before the pixel copy: the screen can change while the shot is taken.
            if (svc.excludedOnScreen()) { bmp.recycle(); processing = false; stop(svc.getString(R.string.ov_live_stopped_excluded)); return }
            lastShotAt = SystemClock.elapsedRealtime()
            val screen = bounds ?: wm.maximumWindowMetrics.bounds
            val map = Mapping(screen.left - loc[0].toFloat(), screen.top - loc[1].toFloat(),
                screen.width().toFloat() / bmp.width, screen.height().toFloat() / bmp.height)
            App.bg.execute {
                // Stopped (or superseded) while this frame waited for the pool: no OCR for it.
                if (!run || my != gen) { bmp.recycle(); App.ui { processing = false; schedule() }; return@execute }
                // One software copy of the GPU frame. Its signature is read row by row, so a still
                // screen (most frames) costs no second full-size pixel array.
                // A copy that fails only skips this frame (the next tick tries again).
                val sw = runCatching { if (bmp.config == android.graphics.Bitmap.Config.HARDWARE) bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else bmp }.getOrNull()
                if (sw !== bmp) bmp.recycle()
                if (sw == null) { App.ui { processing = false; schedule() }; return@execute }
                // A whole-display shot starts with the status bar, whose clock is no news.
                val sig = signature(sw, if (bounds == null) (TOP_DP * svc.resources.displayMetrics.density / map.sy).toInt() else 0)
                val changed = lastProcessed?.let { meaningful(it, sig) } ?: true
                if (!changed) {
                    sw.recycle()
                    App.ui {
                        unchanged++
                        // A scroll cleared the boxes but the picture came back the same: they fit again.
                        if (run && overlay?.blocks.isNullOrEmpty()) overlay?.blocks = lastBlocks
                        processing = false; schedule()
                    }
                    return@execute
                }
                val img = runCatching { sw.argb() }.getOrNull() // unreadable frame: retried on the next tick
                sw.recycle()
                if (img == null) { App.ui { processing = false; schedule() }; return@execute }
                App.ui { unchanged = 0 }
                val result = runCatching { translate(img, map, my, src) }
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
                                if (!warnedMissing) { warnedMissing = true; Toast.makeText(svc, e.message ?: svc.getString(R.string.ov_no_offline_mt), Toast.LENGTH_LONG).show() }
                            } else warn("live translation", e)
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
    private fun translate(img: ArgbImage, m: Mapping, my: Int, src: String?): List<LensView.Overlay> {
        // Status bar text (clock, carrier) is not translated; in view coordinates, so it also
        // holds for a window shot that starts below the status bar.
        val top = TOP_DP * svc.resources.displayMetrics.density
        val lines = LocalOcr.run(img, 1280).filter { l ->
            val b = l.quad.bounds()
            l.confidence >= 0.5f && l.text.count { it.isLetter() } >= 2 && b[1] * m.sy + m.dy >= top
        }
        if (lines.isEmpty() || !run || my != gen) return emptyList()
        val blocks = TextLayout.groupBlocks(lines)
        val texts = blocks.map { Paragraphs.paragraph(it.lines) }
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
        val out = Translation.translate(texts, engine = "local", source = src, each = { i, text -> publish(i, text) })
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

    /** A coarse brightness grid below [skipTop], read row by row so a still screen costs no copy. */
    private fun signature(img: android.graphics.Bitmap, skipTop: Int): IntArray {
        val width = img.width
        val line = IntArray(width)
        return ScreenSignature.of(width, img.height, skipTop, SIG_ROW_PX, SIG_COLS) { y ->
            img.getPixels(line, 0, width, 0, y, width, 1)
            line
        }
    }

    private fun meaningful(a: IntArray, b: IntArray) = ScreenSignature.meaningful(a, b)

    /** An excluded app became visible (called from the accessibility service on a window change). */
    fun checkExcluded() {
        if (run && svc.excludedOnScreen()) stop(svc.getString(R.string.ov_live_stopped_excluded))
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
        wait.cancel()
        handler.removeCallbacks(timeout)
        next?.let { handler.removeCallbacks(it) }
        next = null
        overlay?.let { runCatching { wm.removeViewImmediate(it) } } // already gone: harmless
        overlay = null
        control?.destroy()
        control = null
        // The picker is a window of its own: it must not outlive the mode.
        picker?.let { runCatching { it.dismiss() } } // already dismissed: harmless
        picker = null
        runCatching { svc.unregisterReceiver(screenOff) } // not registered when start failed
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
