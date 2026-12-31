package org.quesel.core.queselocr

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import java.util.function.BooleanSupplier
import org.quesel.core.ocr.ArgbImage

/**
 * One Quesel OCR engine (profile + model root) for one image at a time.
 *
 * The engine owns worker threads and lazily loads per-script readers, so it is not safe to
 * call concurrently. Calls are serialised by [lock]; [close] marks the engine closed first so
 * new calls fail immediately, then waits for the call in flight (if any) and destroys the
 * native engine only after it returned. Closing twice is a no-op.
 */
class QueselOcrEngine private constructor(
    private val backend: QueselOcrBackend,
    private var handle: Long,
) : Closeable {
    private val lock = ReentrantLock()
    private val closed = AtomicBoolean(false)

    /** Reads one packed ARGB image (Bitmap.Config.ARGB_8888 memory). */
    fun run(image: ArgbImage): QueselOcrResult =
        read(image, null) ?: throw IOException("the Quesel OCR run was cancelled")

    /** The same, ended soon after [cancelled] says so: null then. It is asked often and must be quick. */
    fun run(image: ArgbImage, cancelled: () -> Boolean): QueselOcrResult? = read(image, BooleanSupplier(cancelled))

    private fun read(image: ArgbImage, cancelled: BooleanSupplier?): QueselOcrResult? = exclusive {
        checkOpen()
        backend.runArgb(handle, image.pixels, image.width, image.height, image.width, cancelled)
            ?.let(QueselOcrResultCodec::decode)
    }

    /** Reads RGBA8888 bytes from a direct ByteBuffer (row stride in bytes). */
    fun runRgba(buffer: ByteBuffer, width: Int, height: Int, strideBytes: Int): QueselOcrResult =
        exclusive {
            checkOpen()
            QueselOcrResultCodec.decode(backend.runRgba(handle, buffer, width, height, strideBytes))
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
        if (closed.get() || handle == 0L) throw IllegalStateException("the Quesel OCR engine is closed")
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
        ): QueselOcrEngine {
            QueselOcrJni.ensureLoaded()
            return create(QueselOcrJni, profile, modelRoot, recWorkers, bigCores)
        }

        /** Same as [open] with a test-selected JNI backend (the host exact-parity build). */
        internal fun openWith(
            backend: QueselOcrBackend,
            profile: File,
            modelRoot: File,
            recWorkers: Int = 0,
            bigCores: Int = 0,
        ): QueselOcrEngine = create(backend, profile, modelRoot, recWorkers, bigCores)

        private fun create(
            backend: QueselOcrBackend,
            profile: File,
            modelRoot: File,
            recWorkers: Int,
            bigCores: Int,
        ): QueselOcrEngine {
            val created = backend.create(
                profile.absolutePath, modelRoot.absolutePath, recWorkers, bigCores,
            )
            if (created == 0L) throw IOException("could not create the Quesel OCR engine")
            return QueselOcrEngine(backend, created)
        }
    }
}
