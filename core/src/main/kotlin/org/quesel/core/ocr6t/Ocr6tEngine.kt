package org.quesel.core.ocr6t

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import org.quesel.core.ocr.ArgbImage

/**
 * One ocr6t engine (profile + model root) for one image at a time.
 *
 * The engine owns worker threads and lazily loads per-script readers, so it is not safe to
 * call concurrently. Calls are serialised by [lock]; [close] marks the engine closed first so
 * new calls fail immediately, then waits for the call in flight (if any) and destroys the
 * native engine only after it returned. Closing twice is a no-op.
 */
class Ocr6tEngine private constructor(
    private val backend: Ocr6tBackend,
    private var handle: Long,
) : Closeable {
    private val lock = ReentrantLock()
    private val closed = AtomicBoolean(false)

    /** Reads one packed ARGB image (Bitmap.Config.ARGB_8888 memory). */
    fun run(image: ArgbImage): Ocr6tResult = exclusive {
        checkOpen()
        Ocr6tResultCodec.decode(
            backend.runArgb(handle, image.pixels, image.width, image.height, image.width),
        )
    }

    /** Reads RGBA8888 bytes from a direct ByteBuffer (row stride in bytes). */
    fun runRgba(buffer: ByteBuffer, width: Int, height: Int, strideBytes: Int): Ocr6tResult =
        exclusive {
            checkOpen()
            Ocr6tResultCodec.decode(backend.runRgba(handle, buffer, width, height, strideBytes))
        }

    /** Calls init() again; newly downloaded optional models are picked up. */
    fun reinit() = exclusive {
        checkOpen()
        backend.reinit(handle)
    }

    /** Frees cached ncnn buffers (models stay loaded); never runs during a call. */
    fun trim() = exclusive {
        checkOpen()
        backend.trim(handle)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        lock.lock()
        try {
            val h = handle
            handle = 0L
            if (h != 0L) backend.destroy(h)
        } finally {
            lock.unlock()
        }
    }

    private fun checkOpen() {
        if (closed.get() || handle == 0L) throw IllegalStateException("the ocr6t engine is closed")
    }

    /** The one serialisation point for every engine call; the test hook checks it too. */
    internal fun <T> exclusive(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    companion object {
        /**
         * Loads [profile] with model paths under [modelRoot], applies the device defaults from
         * the CPU layout, then overrides rec_workers and big_cores only when > 0, and inits.
         */
        fun open(
            profile: File,
            modelRoot: File,
            recWorkers: Int = 0,
            bigCores: Int = 0,
        ): Ocr6tEngine {
            Ocr6tJni.ensureLoaded()
            return create(Ocr6tJni, profile, modelRoot, recWorkers, bigCores)
        }

        /** Same as [open] with a test-selected JNI backend (the host exact-parity build). */
        internal fun openWith(
            backend: Ocr6tBackend,
            profile: File,
            modelRoot: File,
            recWorkers: Int = 0,
            bigCores: Int = 0,
        ): Ocr6tEngine = create(backend, profile, modelRoot, recWorkers, bigCores)

        private fun create(
            backend: Ocr6tBackend,
            profile: File,
            modelRoot: File,
            recWorkers: Int,
            bigCores: Int,
        ): Ocr6tEngine {
            val created = backend.create(
                profile.absolutePath, modelRoot.absolutePath, recWorkers, bigCores,
            )
            if (created == 0L) throw IOException("could not create the ocr6t engine")
            return Ocr6tEngine(backend, created)
        }
    }
}
