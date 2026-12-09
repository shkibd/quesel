package org.quesel.ui.lens

import android.graphics.Bitmap
import android.graphics.Rect
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ocr.ArgbImage
import org.quesel.ml.argb
import org.quesel.ui.MultiSearch
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Owns the captured screenshot and everything that is cut out of it. The frame may be a
 * hardware bitmap, so reading it is a copy back from graphics memory; every worker that needs
 * it takes a lease, and the frame is recycled only after the activity released it and the last
 * lease ended. A software copy of all pixels ([withPixels]) is cached while readers use it,
 * because cutting regions out of that array costs next to nothing.
 */
class FrameStore(initial: Bitmap?, private val onError: (Throwable) -> Unit) {
    @Volatile private var bitmap: Bitmap? = initial
    /** Background tasks still reading the frame; it is recycled when the last one ends after [release]. */
    private val users = AtomicInteger(0)
    @Volatile private var finished = false
    private val recycleLock = Any()

    private var pixelCache: ArgbImage? = null
    private var pixelUsers = 0
    /** Pre-read and the automatic QR scan, from scheduling to completion: the copy outlives both. */
    private var eagerPixels = 0
    private val pixelLock = Any()

    val released: Boolean get() = finished
    val frame: Bitmap? get() = bitmap

    /**
     * Runs [task] on a background thread with the frame kept alive. An unexpected throwable is
     * logged and reported once instead of escaping to the pool's uncaught handler, which would
     * kill the process and lose the overlay.
     */
    fun onWorker(task: () -> Unit) = onWorker(task) {}

    /** Like [onWorker], but [always] runs even when the overlay was released before the task started. */
    fun onWorker(task: () -> Unit, always: () -> Unit) {
        users.incrementAndGet()
        App.bg.execute {
            try {
                if (!finished) task()
            } catch (t: Throwable) {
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
     * A software copy of [r] of [f] that the caller owns and may recycle. Never the frame itself:
     * for a rect covering the whole frame, createBitmap returns the frame unchanged.
     */
    fun cropOf(f: Bitmap, r: Rect): Bitmap {
        val c = Bitmap.createBitmap(f, r.left, r.top, r.width(), r.height())
        val copy = c.copy(Bitmap.Config.ARGB_8888, false)
        if (c !== f && c !== copy) c.recycle()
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
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        scaled.recycle()
        return out.toByteArray()
    }

    /** The picture uploaded for a selection, or for several areas combined into one. */
    fun selectionJpeg(rect: Rect?, rects: List<Rect> = listOfNotNull(rect)): ByteArray {
        if (rects.size > 1) return withPixels { MultiSearch.jpeg(it, rects) }
        return useFrame { f ->
            val r = rects.firstOrNull() ?: Rect(0, 0, f.width, f.height)
            jpegOf(f, r, Prefs.imageMaxSide, Prefs.imageQuality.coerceIn(40, 95))
        } ?: throw IllegalStateException(App.instance.getString(R.string.ov_error_no_frame))
    }

    /** Software copy of the frame's pixels, made while a reader needs it. */
    fun <T> withPixels(r: Rect? = null, block: (ArgbImage) -> T): T {
        var full = synchronized(pixelLock) { pixelCache?.also { pixelUsers++ } }
        if (full == null) {
            // The hardware-frame copy is slow; do it outside the lock, with a frame lease so a
            // concurrent release cannot recycle the frame under the read.
            val fresh = useFrame { it.argb() } ?: throw IllegalStateException(App.instance.getString(R.string.ov_error_no_frame))
            full = synchronized(pixelLock) {
                val c = pixelCache ?: fresh.also { pixelCache = it }
                pixelUsers++
                c
            }
        }
        try {
            val img = if (r == null || (r.left == 0 && r.top == 0 && r.width() == full.width && r.height() == full.height)) full
            else {
                val out = IntArray(r.width() * r.height())
                for (y in 0 until r.height()) System.arraycopy(full.pixels, (r.top + y) * full.width + r.left, out, y * r.width(), r.width())
                ArgbImage(r.width(), r.height(), out)
            }
            return block(img)
        } finally { synchronized(pixelLock) { pixelUsers--; dropPixelsIfIdle() } }
    }

    /** Like [withPixels], but crops straight from the frame when the full-screen cache does not exist yet. */
    fun pixelsFast(r: Rect): ArgbImage {
        val cached = synchronized(pixelLock) { pixelCache?.also { pixelUsers++ } }
        if (cached == null) return (bitmap ?: throw IllegalStateException(App.instance.getString(R.string.ov_error_no_frame))).argb(r)
        try {
            val out = IntArray(r.width() * r.height())
            for (y in 0 until r.height()) System.arraycopy(cached.pixels, (r.top + y) * cached.width + r.left, out, y * r.width(), r.width())
            return ArgbImage(r.width(), r.height(), out)
        } finally { synchronized(pixelLock) { pixelUsers--; dropPixelsIfIdle() } }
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

    private fun recycleIfIdle() {
        if (!finished) return
        // Re-check under the lock: a lease may have started between the first read and the lock.
        synchronized(recycleLock) {
            if (users.get() == 0) { bitmap?.recycle(); bitmap = null }
        }
    }
}
