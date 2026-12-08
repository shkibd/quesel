package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.SystemClock
import android.widget.Toast
import org.quesel.App
import org.quesel.core.ocr.LongShot
import org.quesel.ml.argb
import org.quesel.ui.LensActivity
import java.util.concurrent.CompletableFuture

/**
 * Scrolling capture: takes screenshots while it swipes the app up by about 70% of the screen,
 * stitches them in RAM with [LongShot.Stitcher] and hands the result to the normal overlay. It
 * stops at the end of the scroll (two identical frames), after [MAX_FRAMES], at the pixel cap,
 * when the user taps Stop, when the app on screen changes, or when a secure or excluded window
 * appears. Pixel copies, row matching and composition run on a serial background chain; only
 * window changes run on the main thread. Nothing is written to disk.
 */
class LongCapture(private val svc: EdgeService) {
    private val handler = App.main
    /** Stitcher work in submission order: adds and the final compose never run concurrently. */
    private var chain: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
    /** The streaming form of [LongShot.stitch]; the app has no stitching code of its own. */
    private var stitcher = LongShot.stitch()
    private var run = false
    private var frames = 0
    private var startPackage = ""
    private var started = 0L
    private var control: StopControl? = null
    private var busy = false
    private var retries = 0
    /** A newer capture or the service stopped this session: a queued result must not open. */
    private var cancelled = false

    fun start() {
        if (run) return
        run = true
        started = SystemClock.elapsedRealtime()
        control = StopControl(svc, "Stop") { finish() }.also { it.show() }
        waitForOverlay()
    }

    /** The overlay must be gone before the first frame, or it would be the first thing captured. */
    private fun waitForOverlay() {
        if (!run) return
        val elapsed = SystemClock.elapsedRealtime() - started
        if (elapsed > 4000 || (LensActivity.current == null && elapsed > 250)) shoot()
        else handler.postDelayed({ waitForOverlay() }, 80)
    }

    private fun shoot() {
        if (!run || busy) return
        if (frames >= MAX_FRAMES) { finish(); return }
        val service = live() ?: return
        if (LensActivity.current != null) { abort("The overlay opened"); return }
        if (service.excludedOnScreen()) { abort("Not captured: this app is excluded"); return }
        if (frames == 0 && startPackage.isEmpty()) startPackage = service.appOnScreen()
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) { finish(); return }
        busy = true
        service.takeShot { bmp, code -> onShot(service, bmp, code) }
    }

    private fun onShot(service: EdgeService, bmp: Bitmap?, code: Int) {
        if (!run) { bmp?.recycle(); busy = false; return }
        if (bmp == null) {
            busy = false
            when {
                code == Shots.EXCLUDED -> abort("Not captured: this app is excluded")
                code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> finish("This app blocks screenshots")
                retries < 8 -> {
                    retries++
                    handler.postDelayed({ shoot() }, 400)
                }
                else -> abort("Screenshot failed ($code)")
            }
            return
        }
        // The screen may have changed while it was hidden for the shot.
        if (service.excludedOnScreen()) { bmp.recycle(); busy = false; abort("Not captured: this app is excluded"); return }
        if (LensActivity.current != null) { bmp.recycle(); busy = false; abort("The overlay opened"); return }
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) {
            bmp.recycle(); busy = false; finish(); return
        }
        worker {
            val img = runCatching { bmp.argb() }.getOrNull()
            bmp.recycle()
            val step = if (img == null) null else runCatching { stitcher.add(img) }.getOrNull()
            App.ui { if (run) onStep(step) else busy = false }
        }
    }

    /** A frame was matched and appended off the main thread; decide whether to scroll on. */
    private fun onStep(step: LongShot.Stitcher.Step?) {
        busy = false
        if (step == null) { abort("Could not read the screenshot"); return }
        retries = 0
        if (step.first) {
            frames = 1
            if (startPackage.isEmpty()) startPackage = EdgeService.instance?.appOnScreen().orEmpty()
            gesture()
            return
        }
        frames = stitcher.frameCount
        if (step.offset == 0) { finish(); return } // the app stopped scrolling: two identical frames
        if (step.done || frames >= MAX_FRAMES) { finish(); return }
        gesture()
    }

    /** Swipes up over about 70% of the app's height, then waits for the list to settle. */
    private fun gesture() {
        val service = live() ?: return
        val dm = service.resources.displayMetrics
        val x = dm.widthPixels / 2f
        val path = Path().apply { moveTo(x, dm.heightPixels * 0.82f); lineTo(x, dm.heightPixels * 0.12f) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 1500)).build()
        val ok = runCatching {
            service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) {
                    if (run) handler.postDelayed({ shoot() }, SETTLE_MS)
                }

                override fun onCancelled(d: GestureDescription?) {
                    if (run) abort("Scrolling was cancelled")
                }
            }, null)
        }.getOrDefault(false)
        if (!ok) abort("Could not scroll the screen")
    }

    /** Ends with whatever was captured so far and opens it in the overlay. */
    private fun finish(reason: String? = null) {
        if (!run) return
        run = false
        control?.destroy(); control = null
        val st = stitcher
        worker {
            stitcher = LongShot.stitch()
            // One copy of the stitched rows (into the Bitmap); the frames are let go before it.
            val composed = runCatching { st.finishRaw()?.toBitmap() }
            val bmp = composed.getOrNull()
            val failed = bmp == null && st.frameCount > 0
            App.ui {
                if (!cancelled) {
                    EdgeModes.longFinished(this)
                    if (reason != null) Toast.makeText(svc, reason, Toast.LENGTH_SHORT).show()
                    if (bmp != null) Shot.open(svc, bmp, null, startPackage)
                    else if (failed) Toast.makeText(svc, "The long screenshot is too large to open on this phone", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** Ends without opening anything. */
    private fun abort(reason: String) {
        if (!run) return
        run = false
        cancelled = true
        control?.destroy(); control = null
        stitcher = LongShot.stitch()
        Toast.makeText(svc, reason, Toast.LENGTH_SHORT).show()
        EdgeModes.longFinished(this)
    }

    fun cancel() {
        cancelled = true
        run = false
        control?.destroy(); control = null
        stitcher = LongShot.stitch()
        EdgeModes.longFinished(this)
    }

    fun hideForShot() { control?.hide() }

    fun showAfterShot() { control?.showAgain() }

    private fun worker(task: () -> Unit) {
        chain = chain.thenRunAsync({ runCatching { task() } }, App.bg)
    }

    /** The live service instance; a rebind would leave the pill and this session on a dead one. */
    private fun live(): EdgeService? {
        val now = EdgeService.instance
        if (now == null || now !== svc) { abort("Accessibility service restarted"); return null }
        return now
    }

    private fun LongShot.Raw.toBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    companion object {
        private const val MAX_FRAMES = 12
        private const val SETTLE_MS = 900L
    }
}
