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
 * Live screen translation: every ~1.5 s it screenshots the screen, and when the picture changed
 * meaningfully it reads and translates the text on device and draws the translation over the
 * original positions in a transparent, non-touchable accessibility overlay. It stops when the
 * user taps Stop, when the screen turns off, when an excluded app is visible, when the service is
 * rebound, or after ten minutes. Frames and translations live in RAM only; nothing is uploaded.
 */
class LiveTranslate(private val svc: EdgeService) {
    private val handler = App.main
    private val wm = svc.getSystemService(WindowManager::class.java)
    private var run = false
    private var overlay: LiveOverlayView? = null
    private var control: StopControl? = null
    private var processing = false
    private var lastShotAt = 0L
    private var lastProcessed: IntArray? = null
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
        }
        runCatching { wm.addView(view, lp) }.onSuccess { overlay = view }
        control = StopControl(svc, "Stop") { stop("Live translation stopped") }.also { it.show() }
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

    private fun tick() {
        if (!run || processing) return
        if (EdgeService.instance !== svc) { stop("Live translation stopped: accessibility service restarted") ; return }
        if (svc.excludedOnScreen()) { stop("Live translation stopped: excluded app") ; return }
        val since = SystemClock.elapsedRealtime() - lastShotAt
        if (lastShotAt != 0L && since < INTERVAL_MS) { schedule(INTERVAL_MS - since) ; return }
        processing = true
        gen++
        val my = gen
        val dm = svc.resources.displayMetrics
        val vw = overlay?.width?.takeIf { it > 0 } ?: dm.widthPixels
        val vh = overlay?.height?.takeIf { it > 0 } ?: dm.heightPixels
        svc.takeShot { bmp, code ->
            if (!run) { bmp?.recycle(); processing = false; return@takeShot }
            if (bmp == null) {
                processing = false
                if (code == Shots.EXCLUDED) stop("Live translation stopped: excluded app")
                else if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) stop("Live translation stopped: this app blocks screenshots")
                else schedule(500)
                return@takeShot
            }
            // Check before the pixel copy: the screen can change while the shot is hidden.
            if (svc.excludedOnScreen()) { bmp.recycle(); processing = false; stop("Live translation stopped: excluded app"); return@takeShot }
            lastShotAt = SystemClock.elapsedRealtime()
            App.bg.execute {
                val img = runCatching { bmp.argb() }.getOrNull()
                bmp.recycle()
                if (img == null) { App.ui { processing = false; schedule() }; return@execute }
                val sig = signature(img)
                val changed = lastProcessed?.let { meaningful(it, sig) } ?: true
                if (!changed) { App.ui { processing = false; schedule() }; return@execute }
                val result = runCatching { translate(img, vw, vh, my) }
                App.ui {
                    if (run && my == gen) {
                        result.onSuccess { blocks ->
                            lastProcessed = sig
                            overlay?.blocks = blocks
                        }.onFailure { e ->
                            // A language without an installed model must not end the mode: leave
                            // this frame untranslated, say so once, and wait for the screen to change.
                            if (e is NeedsModelException) {
                                lastProcessed = sig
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
    }

    /** OCR and translation off the main thread; blocks are drawn as each one arrives. */
    private fun translate(img: ArgbImage, viewW: Int, viewH: Int, my: Int): List<LensView.Overlay> {
        val top = TOP_DP * svc.resources.displayMetrics.density
        val lines = LocalOcr.run(img, 1280).filter { l ->
            val b = l.quad.bounds()
            l.confidence >= 0.5f && l.text.count { it.isLetter() } >= 2 && b[1] >= top
        }
        if (lines.isEmpty()) return emptyList()
        val blocks = PaddleOcr.groupBlocks(lines)
        val texts = blocks.map { OverlayStyle.paragraph(it.lines) }
        val sx = if (img.width > 0) viewW.toFloat() / img.width else 1f
        val sy = if (img.height > 0) viewH.toFloat() / img.height else 1f
        val templates = blocks.map { screenOverlay(OverlayStyle.overlayFor(img, it, ""), "", sx, sy) }
        val shown = arrayOfNulls<LensView.Overlay>(blocks.size)
        fun publish(i: Int, text: String) {
            val o = screenOverlay(templates[i], text, 1f, 1f)
            App.ui {
                if (run && my == gen) {
                    shown[i] = o
                    overlay?.blocks = shown.filterNotNull()
                }
            }
        }
        val out = Translation.translate(texts, engine = "local", each = { i, text -> publish(i, text) })
        if (out.engine == "none") return emptyList() // already in the target language
        return blocks.indices.map { screenOverlay(templates[it], out.texts[it], 1f, 1f) }
    }

    private fun screenOverlay(o: LensView.Overlay, text: String, sx: Float, sy: Float): LensView.Overlay {
        val r = o.rect
        return LensView.Overlay(RectF(r.left * sx, r.top * sy, r.right * sx, r.bottom * sy),
            text, o.bg, o.fg, o.lineH * sy, o.angle)
    }

    private fun schedule(delay: Long? = null) {
        if (!run) return
        next?.let { handler.removeCallbacks(it) }
        val wait = delay ?: (INTERVAL_MS - (SystemClock.elapsedRealtime() - lastShotAt)).coerceAtLeast(150)
        next = Runnable { tick() }.also { handler.postDelayed(it, wait) }
    }

    /** A changed screen: a page scroll or new window moves many of the sampled cells. */
    private fun signature(img: ArgbImage): IntArray {
        val n = 32
        val out = IntArray(n * n)
        for (by in 0 until n) for (bx in 0 until n) {
            var sum = 0
            for (k in 0 until 4) {
                val x = ((bx + 0.25f + (k % 2) * 0.5f) * img.width / n).toInt().coerceIn(0, img.width - 1)
                val y = ((by + 0.25f + (k / 2) * 0.5f) * img.height / n).toInt().coerceIn(0, img.height - 1)
                val p = img.pixels[y * img.width + x]
                sum += (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
            }
            out[by * n + bx] = sum / 4
        }
        return out
    }

    private fun meaningful(a: IntArray, b: IntArray): Boolean {
        var changed = 0
        var total = 0
        for (i in a.indices) {
            val d = abs(a[i] - b[i])
            if (d > 8) changed++
            total += d
        }
        return changed >= 8 || total >= a.size * 6
    }

    /** An excluded app became visible (called from the accessibility service on a window change). */
    fun checkExcluded() {
        if (run && svc.excludedOnScreen()) stop("Live translation stopped: excluded app")
    }

    /** The screen scrolled: old boxes are misplaced now, so hide them until the next frame. */
    fun onScroll() {
        if (!run) return
        gen++
        overlay?.blocks = emptyList()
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
        runCatching { svc.unregisterReceiver(screenOff) }
        if (reason != null) Toast.makeText(svc, reason, Toast.LENGTH_SHORT).show()
        EdgeModes.liveFinished(svc, this)
    }

    companion object {
        private const val INTERVAL_MS = 1500L
        private const val TIMEOUT_MS = 10 * 60 * 1000L
        private const val TOP_DP = 24
    }
}
