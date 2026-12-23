package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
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
import org.quesel.core.ocr.ImageBlock
import org.quesel.core.ocr.LiveRemap
import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.Paragraphs
import org.quesel.core.ocr.ScreenMapping
import org.quesel.core.ocr.ScreenSignature
import org.quesel.ml.LocalOcr
import org.quesel.ml.QueselOcr
import org.quesel.ml.NeedsModelException
import org.quesel.net.Translation
import org.quesel.runSafely
import org.quesel.ui.LensView
import org.quesel.ui.OverlayStyle
import kotlin.math.roundToInt

/**
 * Live screen translation: screenshots, then on device reads and translates the text that changed
 * and draws it over the original positions in a transparent, non-touchable accessibility overlay.
 * It stops when the user closes it, the screen turns off, the phone locks, an excluded app is
 * visible, the service is rebound, or after ten minutes. Frames live in RAM only; nothing leaves.
 * Android 14+ captures only the app's window every ~1.5 s; older versions can capture the whole
 * display only, so they shoot after a reported change (no blinking on a still screen).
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
    /** The boxes of [lastProcessed] as fractions of its OCR image: re-placed when they must move. */
    private var lastBlocks: List<LensView.Overlay> = emptyList()
    /** The window geometry [lastBlocks] were placed with, apart from the image signature. */
    private var lastMapping: ScreenMapping? = null
    /** The downscaled frame and its pixels, reused: a live frame arrives every 1.5 s. */
    private var scaledFrame: Bitmap? = null; private var scaledPixels: IntArray? = null; private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    /** Frame scratch: [loc]/[screen] on the main thread, the rest on the serial frame worker. */
    private val loc = IntArray(2); private val screen = Rect(); private val scaleRect = Rect(); private val canvas = Canvas(); private var sigRow = IntArray(0)
    /** Window shots in a row that found nothing new: the timer slows down (Android 14+). */
    private var unchanged = 0
    private var next: Runnable? = null
    /** Invalidates progressive block updates when a newer frame starts; read from [App.bg]. */
    @Volatile private var gen = 0

    private val timeout = Runnable { if (run) stop(svc.getString(R.string.ov_live_stopped_timeout)) }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) stop(reason = null)
        }
    }
    /** Registered in [start] only after the call succeeded; unregistered in [stop]. */
    private var screenOffOn = false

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
        // A receiver that cannot be registered costs the screen-off stop, so it is logged.
        screenOffOn = logged("live translation screen-off receiver") {
            // The system still delivers its own protected broadcasts to a receiver that is not
            // exported; nothing else needs to reach it (the same as LockWatch).
            ContextCompat.registerReceiver(svc, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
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
            if (target != null) { if (target != Prefs.targetLang) warnedMissing = false; Prefs.put("target_lang", target) } else source = src
            control?.setLabel(label())
            // Everything on screen is translated again into the new pair.
            gen++; lastProcessed = null; lastMapping = null; dirty = true
            overlay?.blocks = emptyList()
        }
    }

    private fun tick() {
        if (!run || processing || paused) return
        if (!windowShots && !dirty) return
        if (EdgeService.instance !== svc) { stop(svc.getString(R.string.ov_live_stopped_restarted)) ; return }
        // A lock with the screen still on sends no ACTION_SCREEN_OFF.
        if (svc.keyguardLocked()) { stop(svc.getString(R.string.ov_live_stopped_locked)) ; return }
        if (svc.excludedOnScreen()) { stop(svc.getString(R.string.ov_live_stopped_excluded)) ; return }
        val since = SystemClock.elapsedRealtime() - lastShotAt
        if (lastShotAt != 0L && since < INTERVAL_MS) { schedule(INTERVAL_MS - since) ; return }
        processing = true
        dirty = false; quick = false
        gen++
        val my = gen
        val src = source
        // Where the overlay view sits on screen: picture positions are moved into its coordinates.
        loc[0] = 0; loc[1] = 0; overlay?.getLocationOnScreen(loc)
        if (windowShots) svc.takeAppWindowShot { bmp, bounds, code -> onShot(bmp, bounds, code, my, src) }
        else svc.takeShot { bmp, code -> onShot(bmp, null, code, my, src) }
    }
    /** [bounds]: the captured window on screen; null for a whole-display shot. */
    private fun onShot(bmp: Bitmap?, bounds: Rect?, code: Int, my: Int, src: String?) {
            if (!run) { bmp?.recycle(); processing = false; releaseScratch(); return }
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
            // Window geometry is read here, on the main thread: the worker gets plain numbers.
            if (bounds != null) screen.set(bounds) else screen.set(wm.maximumWindowMetrics.bounds)
            val dx = screen.left - loc[0].toFloat(); val dy = screen.top - loc[1].toFloat()
            val screenW = screen.width(); val screenH = screen.height(); val wholeDisplay = bounds == null
            App.bg.execute {
                // Stopped (or superseded) while this frame waited for the pool: no OCR for it.
                if (!run || my != gen) { bmp.recycle(); App.ui { processing = false; if (!run) releaseScratch(); schedule() }; return@execute }
                // One software copy of the GPU frame; its signature is read row by row, so a still
                // screen costs no second full-size pixel array (a failed copy skips this frame).
                val sw = runSafely { if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false) else bmp }.getOrNull()
                if (sw !== bmp) bmp.recycle()
                if (sw == null) { App.ui { processing = false; if (!run) releaseScratch(); schedule() }; return@execute }
                val placed = ScreenMapping(dx, dy, screenW.toFloat(), screenH.toFloat())
                // A whole-display shot starts with the status bar, whose clock is no news.
                val skipTop = if (wholeDisplay) (TOP_DP * svc.resources.displayMetrics.density * sw.height / screenH).toInt() else 0
                val sig = signature(sw, skipTop)
                val changed = lastProcessed?.let { meaningful(it, sig) } ?: true
                if (!changed) {
                    sw.recycle()
                    App.ui {
                        unchanged++
                        // A scroll cleared the boxes, or the window moved or was resized: re-place the
                        // cached text on the current geometry; unchanged pixels are not read again.
                        if (run && my == gen) LiveRemap.of(lastMapping, overlay?.blocks.isNullOrEmpty(), placed)?.let { m -> lastMapping = m; overlay?.blocks = lastBlocks.map { screenOverlay(it, it.text, m) } }
                        processing = false; if (!run) releaseScratch(); schedule()
                    }
                    return@execute
                }
                // OCR reads at most [OCR_MAX_SIDE]: downscale before the pixel copy, then scale
                // the boxes back with the same factor so they stay on their screen positions.
                val img = runSafely { downscaled(sw) }.getOrNull() // unreadable frame: retried on the next tick
                if (img == null) { App.ui { processing = false; if (!run) releaseScratch(); schedule() }; return@execute }
                App.ui { unchanged = 0 }
                val map = ScreenMapping(dx, dy, screenW.toFloat() / img.width, screenH.toFloat() / img.height)
                val result = runSafely { translate(img, map, my, src) }
                App.ui {
                    if (run && my == gen) {
                        result.onSuccess { (cached, shown) ->
                            lastProcessed = sig
                            lastBlocks = cached; lastMapping = placed
                            overlay?.blocks = shown
                        }.onFailure { e ->
                            // A language without an installed model must not end the mode: leave
                            // this frame untranslated, say so once, and wait for the screen to change.
                            if (e is NeedsModelException) {
                                lastProcessed = sig
                                lastBlocks = emptyList(); lastMapping = placed
                                overlay?.blocks = emptyList()
                                if (!warnedMissing) { warnedMissing = true; Toast.makeText(svc, e.message ?: svc.getString(R.string.ov_no_offline_mt), Toast.LENGTH_LONG).show() }
                            } else warn("live translation", e)
                        }
                    }
                    processing = false; if (!run) releaseScratch(); schedule()
                }
            }
    }
    /** Pixels of [sw] at most [OCR_MAX_SIDE] on the long side; [sw] is recycled here. */
    private fun downscaled(sw: Bitmap): ArgbImage {
        try {
            val f = minOf(1f, OCR_MAX_SIDE / maxOf(sw.width, sw.height).toFloat())
            val old = scaledFrame
            val dst = if (f >= 1f) sw else {
                val w = (sw.width * f).roundToInt().coerceAtLeast(1); val h = (sw.height * f).roundToInt().coerceAtLeast(1)
                val b = if (old != null && old.width == w && old.height == h) old else {
                    old?.recycle(); Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { scaledFrame = it }
                }
                scaleRect.set(0, 0, w, h); canvas.setBitmap(b); canvas.drawBitmap(sw, null, scaleRect, scalePaint); b
            }
            val w = dst.width; val h = dst.height
            val px = scaledPixels?.takeIf { it.size == w * h } ?: IntArray(w * h).also { scaledPixels = it }
            dst.getPixels(px, 0, w, 0, 0, w, h)
            return ArgbImage(w, h, px)
        } finally { sw.recycle() }
    }
    private fun releaseScratch() { scaledFrame?.recycle(); scaledFrame = null; scaledPixels = null; canvas.setBitmap(null); sigRow = IntArray(0) }

    /** OCR and translation off the main thread; blocks are drawn as they arrive, one redraw per frame. */
    private fun translate(img: ArgbImage, m: ScreenMapping, my: Int, src: String?): Pair<List<LensView.Overlay>, List<LensView.Overlay>> {
        // Status bar text (clock, carrier) is not translated; in view coordinates, so it also
        // holds for a window shot that starts below the status bar.
        val top = TOP_DP * svc.resources.displayMetrics.density
        val lines = LocalOcr.run(img, OCR_MAX_SIDE, cancelled = { !run || my != gen }, purge = false).filter { l ->
            val b = l.quad.bounds()
            l.confidence >= 0.5f && l.text.count { it.isLetter() } >= 2 && b[1] * m.sy + m.dy >= top
        }
        if (lines.isEmpty() || !run || my != gen) return emptyList<LensView.Overlay>() to emptyList()
        val blocks = OverlayStyle.blocks(img, lines)
        val texts = blocks.map { Paragraphs.paragraph(it.lines) }
        val image = blocks.map { OverlayStyle.overlayFor(img, it, "") }
        val templates = image.map { screenOverlay(it, "", m) }
        val cached = image.map { screenOverlay(it, it.text, ScreenMapping(0f, 0f, 1f / img.width, 1f / img.height)) }
        val pub = LivePublisher(blocks.size, { run && my == gen }, { overlay?.postOnAnimation(it) }) { overlay?.blocks = it }
        val out = try {
            Translation.translate(texts, engine = "local", source = src, cancelled = { !run || my != gen },
                each = { i, text -> pub.publish(i, templates[i].withText(text)) })
        } finally { pub.finish() }
        if (out.engine == "none") return emptyList<LensView.Overlay>() to emptyList() // already in the target language
        val shown = templates.mapIndexed { i, b -> b.withText(out.texts[i]) }
        return cached.mapIndexed { i, b -> b.withText(out.texts[i]) } to shown
    }
    private fun screenOverlay(o: LensView.Overlay, text: String, m: ScreenMapping): LensView.Overlay {
        val p = ImageBlock(o.rect.left, o.rect.top, o.rect.right, o.rect.bottom, o.lineH, o.pitch).place(m.dx, m.dy, m.sx, m.sy)
        return LensView.Overlay(RectF(p.left, p.top, p.right, p.bottom), text, o.bg, o.fg, p.lineH, o.angle, p.pitch)
    }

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
        val line = if (sigRow.size == width) sigRow else IntArray(width).also { sigRow = it }
        return ScreenSignature.of(width, img.height, skipTop, SIG_ROW_PX, SIG_COLS) { y ->
            img.getPixels(line, 0, width, 0, y, width, 1)
            line
        }
    }

    private fun meaningful(a: IntArray, b: IntArray) = ScreenSignature.meaningful(a, b)

    /** An excluded app became visible (called from the accessibility service on a window change). */
    fun checkExcluded() {
        if (!run) return
        // Lockdown shows the lock screen with the screen on: no SCREEN_OFF arrives.
        if (svc.keyguardLocked()) stop(svc.getString(R.string.ov_live_stopped_locked))
        else if (svc.excludedOnScreen()) stop(svc.getString(R.string.ov_live_stopped_excluded))
        else onChanged(settled = true)
    }

    /** The screen scrolled: old boxes are misplaced now, so hide them until the next frame. */
    fun onScroll() {
        if (!run) return
        gen++
        overlay?.blocks = emptyList()
        onChanged(settled = true)
    }

    fun hideForShot() { overlay?.visibility = View.INVISIBLE; control?.hide() }

    fun showAfterShot() { if (!run) return; overlay?.visibility = View.VISIBLE; control?.showAgain() }

    private var warnedMissing = false

    fun stop(reason: String? = null) {
        if (!run) return
        run = false
        // One purge for the whole session: a purge per frame would refault every live frame.
        App.bg.execute { Ncnn.purge(); QueselOcr.trimNow() }
        // Drop the cached translations with the windows: nothing of the old screen may show again.
        gen++; lastProcessed = null; lastBlocks = emptyList(); lastMapping = null; overlay?.blocks = emptyList()
        wait.cancel()
        handler.removeCallbacks(timeout)
        next?.let { handler.removeCallbacks(it) }
        next = null
        overlay?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
        overlay = null
        control?.destroy()
        control = null
        // The picker is a window of its own: it must not outlive the mode.
        picker?.let { runSafely { it.dismiss() } } // already dismissed: harmless
        picker = null
        if (screenOffOn) { runSafely { svc.unregisterReceiver(screenOff) } ; screenOffOn = false }
        if (!processing) releaseScratch() // a frame in flight frees the buffers when it ends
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
        /** OCR and the pixel copy read at most this long side; boxes scale back to screen pixels. */
        private const val OCR_MAX_SIDE = 1280
    }
}
