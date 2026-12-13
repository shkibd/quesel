package org.quesel.capture
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.widget.Toast
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Work
import org.quesel.runSafely
import org.quesel.core.capture.CaptureKind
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
    enum class Direction(val pref: String) {
        DOWN("down"), UP("up"), BOTH("both");
        fun label(context: Context): String = context.getString(when (this) {
            DOWN -> R.string.ov_down; UP -> R.string.ov_up; BOTH -> R.string.ov_whole_page
        })
        companion object {
            /** The direction a setting names; null asks with the menu. */
            fun of(pref: String): Direction? = entries.firstOrNull { it.pref == pref }
        }
    }

    private val wait = OverlayWait()
    private val work = Work() // delayed steps: finishing, aborting or stopping removes them all
    /** Stitcher work in submission order: adds and the final compose never run concurrently. */
    private var chain: CompletableFuture<Void?> = CompletableFuture.completedFuture(null)
    /** The streaming form of [LongShot.stitch], created in [begin]; null while no capture runs. */
    private var stitcher: LongShot.Stitcher? = null
    @Volatile private var run = false // read from the serial worker too: a stop must not pay for a pixel copy
    private var frames = 0
    private var startPackage = ""
    private var control: LongControl? = null
    private var direction = Direction.DOWN
    /** A direction was chosen and capture started (or is waiting for the overlay to close). */
    private var begun = false
    private var settleMs = SETTLE_MS
    /** Shown when the capture ends, not during it, where a toast would end up in a frame. */
    private var notice: String? = null
    private var busy = false
    /** The preflight picture, kept when the page is already at the top so it becomes the first frame. */
    private var firstFrame: Bitmap? = null
    private var retries = 0
    /** A newer capture or the service stopped this session: a queued result must not open. */
    private var cancelled = false

    fun start() {
        if (run) return
        run = true
        val ui = LongControl(svc, onChoose = ::begin, onStop = { stop() }, onCancel = { cancel() },
            onBroken = { abort(svc.getString(R.string.ov_could_not_show_controls)) })
        control = ui
        val preset = Direction.of(Prefs.longDirection)
        if (preset != null) { begin(preset); return }
        if (!ui.showChooser()) { abort(svc.getString(R.string.ov_could_not_show_controls)); return }
        // A menu nobody answers does not stay over the apps for good.
        work.postDelayed(CHOOSER_TIMEOUT_MS) { if (run && !begun) cancel() }
    }

    private fun begin(dir: Direction) {
        if (!run || begun) return
        begun = true
        direction = dir
        settleMs = if (Prefs.longSlow) SLOW_SETTLE_MS else SETTLE_MS
        // Upward, a frame without overlap is a refresh or another screen rather than more page.
        val (top, bottom) = systemBars(svc)
        stitcher = LongShot.stitch(upward = dir == Direction.UP, jumps = dir != Direction.UP, top = top, bottom = bottom)
        // Without its pill a capture could not be stopped.
        if (control?.showRunning(if (dir == Direction.BOTH) svc.getString(R.string.ov_to_the_top) else dir.label(svc)) != true) {
            abort(svc.getString(R.string.ov_could_not_show_controls)); return
        }
        wait.start { if (dir == Direction.BOTH) preflight() else shoot() }
    }
    /** Stop: opens what was captured, or says that nothing was. */
    private fun stop() {
        // A shot still in flight is dropped: run is false when it arrives.
        if (run && frames == 0) { abort(svc.getString(R.string.ov_nothing_captured)); return }
        finish()
    }
    /** [Direction.BOTH] acts before its first frame: an app that blocks screenshots or is excluded
     *  is never scrolled; the picture is the first frame when the page is already at the top. */
    private fun preflight() {
        if (!run) return
        val service = live() ?: return
        if (LensActivity.current != null) { abort(svc.getString(R.string.ov_overlay_opened)); return }
        if (service.excludedOnScreen()) { abort(svc.getString(R.string.ov_not_captured_excluded)); return }
        busy = true
        service.takeShot { bmp, code ->
            busy = false
            if (!run) bmp?.recycle()
            else if (bmp != null) { firstFrame = bmp; seekTop(0) }
            // The preflight only checks: any failure ends the capture before it scrolls anything.
            else abort(svc.preflightFailure(code))
        }
    }

    /** [Direction.BOTH]: accessibility scroll steps towards the top (never a pull to refresh), then
     *  the capture runs downward; an app that reports no scroller is captured from where it is. */
    private fun seekTop(steps: Int) {
        if (!run) { dropFirstFrame(); return }
        val service = live() ?: return
        if (LensActivity.current != null) { abort(svc.getString(R.string.ov_overlay_opened)); return }
        if (service.excludedOnScreen()) { abort(svc.getString(R.string.ov_not_captured_excluded)); return }
        if (steps == 0) {
            startPackage = service.appOnScreen()
            // The probe walks the accessibility tree: off the main thread.
            ScrollProbe.probe(service, up = true) { probe ->
                if (targetChanged(service, service.getString(R.string.ov_app_changed))) return@probe
                // Said when the capture ends: a toast now would be in the first frame.
                if (probe.canScroll == null) notice = svc.getString(R.string.ov_no_scroll_report)
                topStep(service, steps)
            }
            return
        }
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) {
            abort(svc.getString(R.string.ov_app_changed)); return
        }
        topStep(service, steps)
    }

    /** One accessibility scroll step towards the top, then the next step or the first frame. */
    private fun topStep(service: EdgeService, steps: Int) {
        if (!run || steps >= MAX_TOP_STEPS) { dropFirstFrame(); startShooting(steps); return }
        ScrollProbe.scrollTowardsTop(service) { moved ->
            if (!run) { dropFirstFrame(); return@scrollTowardsTop }
            // The page moved after the preflight shot: that picture is stale.
            if (moved) { dropFirstFrame(); work.postDelayed(TOP_STEP_MS) { seekTop(steps + 1) } } else startShooting(steps)
        }
    }

    private fun startShooting(steps: Int) {
        if (!run) { dropFirstFrame(); return }
        control?.setStatus(direction.label(svc))
        if (steps == 0) shoot() else { dropFirstFrame(); work.postDelayed(settleMs) { shoot() } }
    }

    private fun shoot() {
        if (!run || busy) return
        if (frames >= MAX_FRAMES) { finish(); return }
        val service = live() ?: return
        if (LensActivity.current != null) { abort(svc.getString(R.string.ov_overlay_opened)); return }
        if (service.excludedOnScreen()) { abort(svc.getString(R.string.ov_not_captured_excluded)); return }
        // Learned from the first frame that names it; an app change is only seen against it.
        if (startPackage.isEmpty()) startPackage = service.appOnScreen()
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) { finish(); return }
        // Already at the top after the preflight shot: that picture is the first frame, no second
        // shot of the same screen (and no wait for the one-second rate limit).
        val first = if (frames == 0) firstFrame.also { firstFrame = null } else null
        busy = true
        if (first != null) onShot(service, first, 0) else service.takeShot { bmp, code -> onShot(service, bmp, code) }
    }

    private fun onShot(service: EdgeService, bmp: Bitmap?, code: Int) {
        if (!run) { bmp?.recycle(); busy = false; return }
        if (bmp == null) {
            busy = false
            val failure = shotFailure(code)
            if (failure == null) {
                if (retries < 8) { retries++; work.postDelayed(400) { shoot() } }
                else abort(svc.getString(R.string.ov_screenshot_failed, code))
            } else if (failure.finish) finish(svc.shotMessage(failure, code))
            else abort(svc.shotMessage(failure, code))
            return
        }
        // The screen may have changed while it was hidden for the shot.
        if (service.excludedOnScreen()) { bmp.recycle(); busy = false; abort(svc.getString(R.string.ov_not_captured_excluded)); return }
        if (LensActivity.current != null) { bmp.recycle(); busy = false; abort(svc.getString(R.string.ov_overlay_opened)); return }
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) {
            bmp.recycle(); busy = false; finish(); return
        }
        // Captured on the main thread: the worker must not read a field another path can replace.
        val st = requireNotNull(stitcher) { "a frame arrived before begin" }
        worker {
            // A stop while this frame waited in the chain must not pay for the pixel copy.
            if (!run) { bmp.recycle(); App.ui { busy = false }; return@worker }
            // An unreadable or unmatched frame ends the capture with a message (onStep null).
            val img = runSafely { bmp.argb() }.getOrNull(); bmp.recycle()
            val step = if (img == null) null else runSafely { st.add(img) }.getOrNull()
            App.ui { if (run) onStep(step) else busy = false }
        }
    }

    /** A frame was matched and appended off the main thread; decide whether to scroll on. */
    private fun onStep(step: LongShot.Stitcher.Step?) {
        busy = false
        if (step == null) { abort(svc.getString(R.string.ov_could_not_read_screenshot)); return }
        retries = 0
        if (step.first) {
            frames = 1
            control?.setStatus(svc.getString(R.string.ov_long_status_frames, direction.label(svc), 1))
            if (startPackage.isEmpty()) startPackage = EdgeService.instance?.appOnScreen().orEmpty()
            gesture()
            return
        }
        frames = step.count
        control?.setStatus(svc.getString(R.string.ov_long_status_frames, direction.label(svc), frames))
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
        if (LensActivity.current != null) { abort(svc.getString(R.string.ov_overlay_opened)); return }
        if (service.excludedOnScreen()) { abort(svc.getString(R.string.ov_not_captured_excluded)); return }
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) { finish(); return }
        val up = direction == Direction.UP
        ScrollProbe.probe(service, up) { probe ->
            if (targetChanged(service)) return@probe
            val more = probe.canScroll
            if (more == false || (up && more == null)) {
                val reason = when {
                    frames > 1 -> null
                    more == false -> svc.getString(if (up) R.string.ov_already_top else R.string.ov_already_end)
                    else -> svc.getString(R.string.ov_not_scrolled_up)
                }
                finish(reason)
                return@probe
            }
            dispatchScroll(service, probe.area, up)
        }
    }

    /** The swipe itself, from a probe that ran off the main thread. */
    private fun dispatchScroll(service: EdgeService, area: Rect, up: Boolean) {
        val x = area.exactCenterX()
        val h = area.height()
        val pillTop = service.resources.displayMetrics.heightPixels - LongControl.reservedBottom(service)
        // Upward the swipe starts below a tall or collapsing toolbar, which would not scroll the list.
        val (from, to) = if (up) area.top + h * 0.25f to area.top + h * 0.92f
        else minOf(area.top + h * 0.82f, pillTop - 8f) to area.top + h * 0.12f
        if (kotlin.math.abs(from - to) < h * 0.3f) { finish(if (frames > 1) null else svc.getString(R.string.ov_window_too_small)); return }
        val path = Path().apply { moveTo(x, from); lineTo(x, to) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 1500)).build()
        val ok = logged("long screenshot scroll") {
            service.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) {
                    if (run) work.postDelayed(settleMs) { shoot() }
                }

                override fun onCancelled(d: GestureDescription?) {
                    if (run) abort(svc.getString(R.string.ov_scrolling_cancelled))
                }
            }, null)
        }.getOrDefault(false)
        if (!ok) abort(svc.getString(R.string.ov_could_not_scroll))
    }

    /** Ends with whatever was captured so far and opens it in the overlay. */
    private fun finish(reason: String? = null) {
        if (!run) return
        run = false; dropFirstFrame()
        wait.cancel(); work.cancel()
        control?.destroy(); control = null
        val st = stitcher ?: return
        stitcher = null
        worker {
            // One copy of the stitched rows (into the Bitmap); the frames are let go before it.
            val composed = runSafely { st.finishBands()?.toBitmap() }
            val bmp = composed.getOrNull()
            val failed = bmp == null && st.frameCount > 0
            App.ui {
                // A lock, rotation or teardown while composing opens nothing, nor does a lock not yet broadcast.
                EdgeModes.longFinished(this)
                if (cancelled || EdgeService.instance !== svc || svc.keyguardLocked()) { bmp?.recycle(); return@ui }
                (reason ?: notice)?.let { Toast.makeText(svc, it, Toast.LENGTH_LONG).show() }
                if (bmp != null) { ScreenText.clear(); Shot.open(svc, bmp, null, startPackage, CaptureKind.LONG) } // no older read joins it
                else if (failed) Toast.makeText(svc, svc.getString(R.string.ov_long_too_large), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Rotation or a lock: a running capture stops; one being composed opens nothing. */
    fun rotated() { if (run) abort(svc.getString(R.string.ov_long_stopped_rotated)) else cancelled = true }
    fun screenLocked() { if (run) cancel() else cancelled = true }
    /** Ends without opening anything. */
    private fun abort(reason: String) {
        if (!run) return
        run = false; dropFirstFrame()
        cancelled = true
        wait.cancel(); work.cancel()
        control?.destroy(); control = null
        stitcher = null
        Toast.makeText(svc, reason, Toast.LENGTH_SHORT).show()
        EdgeModes.longFinished(this)
    }

    fun cancel() {
        cancelled = true; run = false; dropFirstFrame()
        wait.cancel(); work.cancel()
        control?.destroy(); control = null
        stitcher = null
        EdgeModes.longFinished(this)
    }

    /** The preflight picture is ours until it is the first frame; recycle it if the capture ends first. */
    private fun dropFirstFrame() { firstFrame?.recycle(); firstFrame = null }

    fun hideForShot() { control?.hide() }
    fun showAfterShot() { control?.showAgain() }

    private fun worker(task: () -> Unit) {
        // A task that throws must not break the chain; it is logged and the capture waits for the
        // next shot or timeout.
        chain = chain.thenRunAsync({ logged("long screenshot worker") { task() } }, App.bg)
    }

    /** The live service instance; a rebind would leave the pill and this session on a dead one. */
    private fun live(): EdgeService? {
        val now = EdgeService.instance
        if (now == null || now !== svc) { abort(svc.getString(R.string.ov_a11y_restarted)); return null }
        return now
    }

    /**
     * After an off-main probe the screen may have changed; never act on the old screen. True when
     * the capture was stopped (or finished) instead.
     */
    private fun targetChanged(service: EdgeService, appChanged: String? = null): Boolean {
        if (!run || live() == null) return true
        if (LensActivity.current != null) { abort(svc.getString(R.string.ov_overlay_opened)); return true }
        if (service.excludedOnScreen()) { abort(svc.getString(R.string.ov_not_captured_excluded)); return true }
        if (startPackage.isNotEmpty() && service.appOnScreen().let { it.isNotEmpty() && it != startPackage }) {
            if (appChanged != null) abort(appChanged) else finish(); return true
        }
        return false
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
