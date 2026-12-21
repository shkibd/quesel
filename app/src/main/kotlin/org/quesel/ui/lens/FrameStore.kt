package org.quesel.ui.lens

import android.graphics.Bitmap
import android.graphics.Rect
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.capture.CaptureKind
import org.quesel.ml.argb
import org.quesel.ui.MultiSearch
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns the captured screenshot and everything that is cut out of it. The frame may be a
 * hardware bitmap, so reading it is a copy back from graphics memory; every worker that needs
 * it takes a lease, and the frame is recycled only after the activity released it and the last
 * lease ended. A software copy of all pixels ([withPixels]) is cached while readers use it,
 * because cutting regions out of that array costs next to nothing.
 *
 * [kind] is how the frame was captured: the scrolling capture's page is always read on device.
 */
class FrameStore(initial: Bitmap?, val kind: CaptureKind = CaptureKind.SCREEN, private val onError: (Throwable) -> Unit) {
    @Volatile private var bitmap: Bitmap? = initial
    /** Background tasks still reading the frame; it is recycled when the last one ends after [release]. */
    private val users = AtomicInteger(0)
    @Volatile private var finished = false
    private val recycleLock = Any()

    private var pixelCache: ArgbImage? = null
    private var pixelUsers = 0
    /** The one full readback in flight: callers that need it wait instead of copying a second time. */
    private var readback: FutureTask<ArgbImage>? = null
    /** Pre-read and the automatic QR scan, from scheduling to completion: the copy outlives both. */
    private var eagerPixels = 0
    private val pixelLock = Any()

    val released: Boolean get() = finished
    val frame: Bitmap? get() = bitmap

    /**
     * Runs [task] on a background thread with the frame kept alive. An unexpected exception is
     * logged and reported once instead of escaping to the pool's uncaught handler, which would
     * kill the process and lose the overlay. Fatal errors still propagate.
     * Work started through [WorkController] catches its Exception in `runSafely` and
     * delivers it to its own `done`, so the busy indicator is reset and the task's retry is shown.
     */
    fun onWorker(task: () -> Unit) = onWorker(task) {}

    /** Like [onWorker], but [always] runs even when the overlay was released before the task started. */
    fun onWorker(task: () -> Unit, always: () -> Unit) = onPool(App.bg, task, always)

    /**
     * Like [onWorker], for work the user is waiting for (a selection's read, a translation after
     * a tap): it runs at default priority on [App.work] instead of behind [App.bg]'s background
     * work. The frame lease and the recycling rules are the same.
     */
    fun onWork(task: () -> Unit) = onPool(App.work, task) {}

    /** Like [onWork], but [always] runs even when the overlay was released before the task started. */
    fun onWork(task: () -> Unit, always: () -> Unit) = onPool(App.work, task, always)

    private fun onPool(pool: java.util.concurrent.ExecutorService, task: () -> Unit, always: () -> Unit) {
        users.incrementAndGet()
        pool.execute {
            try {
                if (!finished) task()
            } catch (t: Exception) {
                if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "background task failed", t)
                onError(t)
            } finally {
                try {
                    always()
                } finally {
                    users.decrementAndGet()
                    recycleIfIdle()
                }
            }
        }
    }

    /**
     * Runs [block] with the frame while holding a lease, so the frame cannot be recycled under
     * it. Null when there is no frame any more (the overlay was released and drained).
     */
    fun <T> useFrame(block: (Bitmap) -> T): T? {
        val f = synchronized(recycleLock) { bitmap?.also { users.incrementAndGet() } } ?: return null
        try {
            return block(f)
        } finally {
            synchronized(recycleLock) { users.decrementAndGet() }
            recycleIfIdle()
        }
    }

    /**
     * A software ARGB_8888 copy of [r] of [f] that the caller owns and may recycle. A crop that
     * already is such a bitmap is handed over as it is; the frame itself never is (createBitmap
     * returns it unchanged for a whole unscaled crop), and a hardware crop is copied once.
     */
    fun cropOf(f: Bitmap, r: Rect): Bitmap {
        val c = Bitmap.createBitmap(f, r.left, r.top, r.width(), r.height())
        if (c !== f && c.config == Bitmap.Config.ARGB_8888) return c
        val copy = c.copy(Bitmap.Config.ARGB_8888, false)
        if (c !== f) c.recycle()
        return copy
    }

    /** [r] of [f] scaled to fit [maxW]×[maxH] in one step: no full-resolution crop first. */
    fun scaledCrop(f: Bitmap, r: Rect, maxW: Int, maxH: Int): Bitmap {
        val s = minOf(1f, maxW.toFloat() / r.width(), maxH.toFloat() / r.height())
        val m = android.graphics.Matrix().apply { setScale(s, s) }
        val cut = Bitmap.createBitmap(f, r.left, r.top, r.width(), r.height(), m, true)
        // The whole frame unscaled comes back as the frame itself: callers recycle the result.
        if (cut === f) return f.copy(Bitmap.Config.ARGB_8888, false)
        // From a hardware frame this is a hardware bitmap: copy it to one the encoder can read.
        return if (cut.config == Bitmap.Config.HARDWARE) cut.copy(Bitmap.Config.ARGB_8888, false).also { cut.recycle() } else cut
    }

    fun scaledCrop(f: Bitmap, r: Rect, maxSide: Int): Bitmap = scaledCrop(f, r, maxSide, maxSide)

    /** JPEG of (a region of) [f], longest side at most [maxSide]: what online recognition uploads. */
    fun jpegOf(f: Bitmap, r: Rect?, maxSide: Int, quality: Int): ByteArray {
        val rect = r ?: Rect(0, 0, f.width, f.height)
        val scaled = scaledCrop(f, rect, maxSide)
        try {
            val out = ByteArrayOutputStream(64 * 1024)
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            return out.toByteArray()
        } finally {
            scaled.recycle()
        }
    }

    /**
     * The picture uploaded for a selection, or for several areas combined into one. An area with
     * an entry in [objects] (an object's edge, see [org.quesel.core.ocr.cutOut]) is sent without its background.
     */
    fun selectionJpeg(rect: Rect?, rects: List<Rect> = listOfNotNull(rect), objects: List<FloatArray?> = emptyList()): ByteArray {
        if (rects.size > 1 || objects.any { it != null }) return withPixels { MultiSearch.jpeg(it, rects, objects) }
        return useFrame { f ->
            val r = rects.firstOrNull() ?: Rect(0, 0, f.width, f.height)
            jpegOf(f, r, Prefs.imageMaxSide, Prefs.imageQuality.coerceIn(40, 95))
        } ?: throw IllegalStateException(App.instance.getString(R.string.ov_error_no_frame))
    }

    /** Software copy of the frame's pixels, made while a reader needs it. */
    fun <T> withPixels(r: Rect? = null, block: (ArgbImage) -> T): T {
        val full = pixelsNow()
        try {
            val cut = r?.let { clamp(it, full.width, full.height) }
            val img = if (cut == null || (cut.left == 0 && cut.top == 0 && cut.width() == full.width && cut.height() == full.height)) full
            else {
                val out = IntArray(cut.width() * cut.height())
                for (y in 0 until cut.height()) System.arraycopy(full.pixels, (cut.top + y) * full.width + cut.left, out, y * cut.width(), cut.width())
                ArgbImage(cut.width(), cut.height(), out)
            }
            return block(img)
        } finally { synchronized(pixelLock) { pixelUsers--; dropPixelsIfIdle() } }
    }

    /**
     * The cached full image, or one readback that every overlapping caller shares. The caller that
     * starts it runs it outside the lock; the others wait, so a stampede costs one copy, not one each.
     */
    private fun pixelsNow(): ArgbImage {
        synchronized(pixelLock) { pixelCache?.let { pixelUsers++; return it } }
        var start: FutureTask<ArgbImage>? = null
        val pending: FutureTask<ArgbImage>
        synchronized(pixelLock) {
            pixelCache?.let { pixelUsers++; return it }
            val running = readback
            if (running != null) pending = running
            else {
                val task = FutureTask(Callable { useFrame { it.argb() } ?: throw IllegalStateException(App.instance.getString(R.string.ov_error_no_frame)) })
                readback = task
                start = task
                pending = task
            }
        }
        start?.run()
        val fresh = try {
            pending.get()
        } catch (e: ExecutionException) {
            synchronized(pixelLock) { if (readback === pending) readback = null }
            throw e.cause ?: e
        }
        synchronized(pixelLock) {
            val c = pixelCache ?: fresh.also { pixelCache = it }
            if (readback === pending) readback = null
            pixelUsers++
            return c
        }
    }

    /**
     * Like [withPixels], but crops straight from the frame when the full-screen cache does not
     * exist yet. The frame is read under a lease: a release during this call must not recycle it.
     */
    fun pixelsFast(r: Rect): ArgbImage {
        val cached = synchronized(pixelLock) { pixelCache?.also { pixelUsers++ } }
        if (cached != null) {
            try {
                val cut = clamp(r, cached.width, cached.height)
                val out = IntArray(cut.width() * cut.height())
                for (y in 0 until cut.height()) System.arraycopy(cached.pixels, (cut.top + y) * cached.width + cut.left, out, y * cut.width(), cut.width())
                return ArgbImage(cut.width(), cut.height(), out)
            } finally { synchronized(pixelLock) { pixelUsers--; dropPixelsIfIdle() } }
        }
        return useFrame { f -> f.argb(clamp(r, f.width, f.height)) }
            ?: throw IllegalStateException(App.instance.getString(R.string.ov_error_no_frame))
    }

    /** Runs an open-path task on a worker; the pixel copy is kept while it may still need it. */
    fun runEager(task: () -> Unit) {
        synchronized(pixelLock) { eagerPixels++ }
        onWorker(task) { synchronized(pixelLock) { eagerPixels--; dropPixelsIfIdle() } }
    }

    /** Drops the frame now when no task holds it and the overlay is gone; called from [release]. */
    fun release() {
        finished = true
        recycleIfIdle()
        // Do not take the pixel lock here: a reader may be copying the hardware frame under it,
        // and release runs on the UI thread. The copy is dropped on a worker once readers end.
        App.bg.execute { synchronized(pixelLock) { dropPixelsIfIdle() } }
    }

    private fun dropPixelsIfIdle() { if (pixelUsers == 0 && eagerPixels == 0) pixelCache = null }

    /** [r] cut to a [w]×[h] image: a region past an edge is trimmed, never read out of bounds. */
    private fun clamp(r: Rect, w: Int, h: Int): Rect {
        val b = Box(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()).clamp(w, h)
        return Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
    }

    private fun recycleIfIdle() {
        if (!finished) return
        // Re-check under the lock: a lease may have started between the first read and the lock.
        synchronized(recycleLock) {
            if (users.get() == 0) { bitmap?.recycle(); bitmap = null }
        }
    }
}
