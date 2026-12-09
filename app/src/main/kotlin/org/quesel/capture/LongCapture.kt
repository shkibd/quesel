package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.SystemClock
import android.widget.Toast
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.LongShot
import org.quesel.ml.argb
import org.quesel.ui.LensActivity
import java.util.concurrent.CompletableFuture

/**
 * Scrolling capture: takes screenshots while it swipes the app by about 70% of the screen,
 * stitches them in RAM with [LongShot.Stitcher] and hands the result to the normal overlay.
 *
 * [Direction.DOWN] captures from the current position towards the end, [Direction.UP] towards the
 * top (stitched upward, so the picture still reads top to bottom), [Direction.BOTH] first goes to
 * the top with accessibility scroll actions and then captures downward: the whole page. The
 * direction comes from settings or from [LongControl]'s menu, shown before anything starts.
 *
 * It stops at the end of the scroll (the app reports it cannot scroll further, or two identical
 * frames), after [MAX_FRAMES], at the pixel cap, when the user taps Stop, when the app on screen
 * changes, or when a secure or excluded window appears. Upward it only swipes while the app
 * reports that it can scroll up, since a downward swipe at the top pulls to refresh. Pixel
 * copies, row matching and composition run on a serial background chain; only window changes run
 * on the main thread. Nothing is written to disk.
 */
class LongCapture(private val svc: EdgeService) {
    /** Which way the page is captured; [BOTH] goes to the top first, then captures downward. */
    enum class Direction(val pref: String, val label: String) {
        DOWN("down", "Down"), UP("up", "Up"), BOTH("both", "Down");

        companion object {
            /** The direction a setting names; null asks with the menu. */
            fun of(pref: String): Direction? = entries.firstOrNull { it.pref == pref }
        }
    }

    private val handler = App.main
    /** Stitcher work in submission order: adds and the final compose never run concurrently. */
    private var chain: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
    /** The streaming form of [LongShot.stitch]; the app has no stitching code of its own. */
    private var stitcher = LongShot.stitch()
    private var run = false
    private var frames = 0
    private var startPackage = ""
    private var started = 0L
    private var control: LongControl? = null
    private var direction = Direction.DOWN
    /** A direction was chosen and capture started (or is waiting for the overlay to close). */
    private var begun = false
    private var settleMs = SETTLE_MS
    /** Shown when the capture ends, not during it, where a toast would end up in a frame. */
    private var notice: String? = null
    private var busy = false
    private var retries = 0
    /** A newer capture or the service stopped this session: a queued result must not open. */
    private var cancelled = false

    fun start() {
        if (run) return
        run = true
        started = SystemClock.elapsedRealtime()
        val ui = LongControl(svc, onChoose = ::begin, onStop = { stop() }, onCancel = { cancel() },
            onBroken = { abort("Could not show the long screenshot controls") })
        control = ui
        val preset = Direction.of(Prefs.longDirection)
        if (preset != null) { begin(preset); return }
        if (!ui.showChooser()) { abort("Could not show the long screenshot controls"); return }
        // A menu nobody answers does not stay over the apps for good.
        handler.postDelayed({ if (run && !begun) cancel() }, CHOOSER_TIMEOUT_MS)
    }

    private fun begin(dir: Direction) {
        if (!run || begun) return
        begun = true
        direction = dir
        settleMs = if (Prefs.longSlow) SLOW_SETTLE_MS else SETTLE_MS
        // Upward, a frame without overlap is a refresh or another screen rather than more page.
        val (top, bottom) = systemBars()
        stitcher = LongShot.stitch(upward = dir == Direction.UP, jumps = dir != Direction.UP, top = top, bottom = bottom)
        // Without its pill a capture could not be stopped.
        if (control?.showRunning(if (dir == Direction.BOTH) "To the top" else dir.label) != true) {
            abort("Could not show the long screenshot controls"); return
        }
        started = SystemClock.elapsedRealtime()
        waitForOverlay { if (dir == Direction.BOTH) preflight() else shoot() }
    }

    /** Stop: opens what was captured, or says that nothing was. */
    private fun stop() {
        // A shot still in flight is dropped: run is false when it arrives.
        if (run && frames == 0) { abort("Nothing captured yet"); return }
        finish()
    }

    /**
     * [Direction.BOTH] acts in the app before its first frame, so one screenshot is taken first
     * (and dropped): an app that blocks screenshots or is excluded is never scrolled.
     */
    private fun preflight() {
        if (!run) return
        val service = live() ?: return
        if (LensActivity.current != null) { abort("The overlay opened"); return }
        if (service.excludedOnScreen()) { abort("Not captured: this app is excluded"); return }
        busy = true
        service.takeShot { bmp, code ->
            bmp?.recycle()
            busy = false
            when {
                !run -> Unit
                code == Shots.LOCKED -> abort("Stopped: the phone locked")
                code == Shots.EXCLUDED -> abort("Not captured: this app is excluded")
                code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> abort("This app blocks screenshots")
                bmp == null -> abort("Screenshot failed ($code)")
                else -> seekTop(0)
            }
        }
    }

    /** The overlay must be gone before the first frame, or it would be the first thing captured. */
    private fun waitForOverlay(then: () -> Unit) {
        if (!run) return
        val elapsed = SystemClock.elapsedRealtime() - started
        if (elapsed > 4000 || (LensActivity.current == null && elapsed > 250)) then()
        else handler.postDelayed({ waitForOverlay(then) }, 80)
    }

    /**
     * [Direction.BOTH]: accessibility scroll steps towards the top, which never pull to refresh,
     * until the app reports the top; then the capture runs downward. An app that reports no
     * scroller is captured downward from where it is.
     */
    private fun seekTop(steps: Int) {
        if (!run) return
        val service = live() ?: return
        if (LensActivity.current != null) { abort("The overlay opened"); return }
        if (service.excludedOnScreen()) { abort("Not captured: this app is excluded"); return }
        if (steps == 0) {
            startPackage = service.appOnScreen()
            // Said when the capture ends: a toast now would be in the first frame.
            if (ScrollProbe.canScroll(service, up = true) == null) notice = "This app does not report its scroll position, so it was captured down from where it was"
        } else if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) {
            abort("The app changed"); return
        }
        if (steps < MAX_TOP_STEPS && ScrollProbe.scrollTowardsTop(service)) {
            handler.postDelayed({ seekTop(steps + 1) }, TOP_STEP_MS)
            return
        }
        control?.setStatus(direction.label)
        if (steps == 0) shoot() else handler.postDelayed({ shoot() }, settleMs)
    }

    private fun shoot() {
        if (!run || busy) return
        if (frames >= MAX_FRAMES) { finish(); return }
        val service = live() ?: return
        if (LensActivity.current != null) { abort("The overlay opened"); return }
        if (service.excludedOnScreen()) { abort("Not captured: this app is excluded"); return }
        // Learned from the first frame that names it; an app change is only seen against it.
        if (startPackage.isEmpty()) startPackage = service.appOnScreen()
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) { finish(); return }
        busy = true
        service.takeShot { bmp, code -> onShot(service, bmp, code) }
    }

    private fun onShot(service: EdgeService, bmp: Bitmap?, code: Int) {
        if (!run) { bmp?.recycle(); busy = false; return }
        if (bmp == null) {
            busy = false
            when {
                code == Shots.LOCKED -> abort("Stopped: the phone locked")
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
            control?.setStatus("${direction.label} · 1")
            if (startPackage.isEmpty()) startPackage = EdgeService.instance?.appOnScreen().orEmpty()
            gesture()
            return
        }
        frames = stitcher.frameCount
        control?.setStatus("${direction.label} · $frames")
        if (step.offset == 0) { finish(); return } // the app stopped scrolling: two identical frames
        if (step.offset < 0 && direction == Direction.UP) { finish(); return } // left out: not more page
        if (step.done || frames >= MAX_FRAMES) { finish(); return }
        gesture()
    }

    /**
     * Swipes over about 70% of the app's height (finger up to capture downward, down to capture
     * upward), then waits for the list to settle. Stops first when the app reports the end; upward
     * it needs the app to report that it can still scroll up.
     */
    private fun gesture() {
        val service = live() ?: return
        // The screen may have changed while the frame was matched: never swipe another app.
        if (LensActivity.current != null) { abort("The overlay opened"); return }
        if (service.excludedOnScreen()) { abort("Not captured: this app is excluded"); return }
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) { finish(); return }
        val up = direction == Direction.UP
        val more = ScrollProbe.canScroll(service, up)
        if (more == false || (up && more == null)) {
            val reason = when {
                frames > 1 -> null
                more == false -> if (up) "Already at the top" else "Already at the end"
                else -> "Not scrolled up: this app does not report its scroll position"
            }
            finish(reason)
            return
        }
        // Within the app's window (split screen), and never starting on the control's pill.
        val area = ScrollProbe.appBounds(service)
        val x = area.exactCenterX()
        val h = area.height()
        val pillTop = service.resources.displayMetrics.heightPixels - LongControl.reservedBottom(service)
        // Upward the swipe starts below a tall or collapsing toolbar, which would not scroll the list.
        val (from, to) = if (up) area.top + h * 0.25f to area.top + h * 0.92f
        else minOf(area.top + h * 0.82f, pillTop - 8f) to area.top + h * 0.12f
        if (kotlin.math.abs(from - to) < h * 0.3f) { finish(if (frames > 1) null else "The window is too small to scroll"); return }
        val path = Path().apply { moveTo(x, from); lineTo(x, to) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 1500)).build()
        val ok = runCatching {
            service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) {
                    if (run) handler.postDelayed({ shoot() }, settleMs)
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
            val composed = runCatching { st.finishBands()?.toBitmap() }
            val bmp = composed.getOrNull()
            val failed = bmp == null && st.frameCount > 0
            App.ui {
                if (!cancelled) {
                    EdgeModes.longFinished(this)
                    (reason ?: notice)?.let { Toast.makeText(svc, it, Toast.LENGTH_LONG).show() }
                    if (bmp != null) Shot.open(svc, bmp, null, startPackage)
                    else if (failed) Toast.makeText(svc, "The long screenshot is too large to open on this phone", Toast.LENGTH_LONG).show()
                } else bmp?.recycle() // a newer capture took over while this one was composed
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

    /**
     * The status bar (with the cutout) and navigation bar heights in screen pixels: fixed rows of
     * every frame, even when the clock or an icon in them changes during the capture.
     */
    private fun systemBars(): Pair<Int, Int> = runCatching {
        val insets = svc.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.windowInsets
        val type = android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
        val i = insets.getInsetsIgnoringVisibility(type)
        i.top to i.bottom
    }.getOrDefault(0 to 0)

    /**
     * Copies the stitched rows band by band and drops each band after it is copied, so the full
     * IntArray is never held next to the full bitmap (the stitcher used to return one).
     */
    private fun LongShot.RawBands.toBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var row = 0
        for (i in bands.indices) {
            val band = bands[i] ?: continue
            val rows = minOf(bandRows, height - row)
            bmp.setPixels(band, 0, width, 0, row, width, rows)
            bands[i] = null
            row += rows
        }
        return bmp
    }

    companion object {
        private const val MAX_FRAMES = 12
        private const val SETTLE_MS = 900L
        /** For pages that load pictures or more items as they scroll. */
        private const val SLOW_SETTLE_MS = 2000L
        /** Accessibility scroll steps towards the top: a page each, with time for its animation. */
        private const val MAX_TOP_STEPS = 50
        private const val TOP_STEP_MS = 400L
        private const val CHOOSER_TIMEOUT_MS = 120_000L
    }
}
