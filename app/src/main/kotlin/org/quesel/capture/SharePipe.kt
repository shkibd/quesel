package org.quesel.capture

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import org.quesel.App
import org.quesel.idlePool
import org.quesel.runSafely
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Writes a shared image to the receiving app's pipe. Two writers at most, each with a deadline, so
 * a receiver that opens the pipe and stops reading cannot pin the shared disk/network pool.
 */
internal object SharePipe {
    private val pool = idlePool("quesel-share", 2, idleSeconds = 60)
    /** Give up when the receiver has accepted nothing for this long. */
    private const val STALL_MS = 30_000L
    private const val CHECK_MS = 5_000L

    /** Writes [data] to [w]'s write end on [pool]; the pipe is closed after [STALL_MS] without progress. */
    fun write(w: ParcelFileDescriptor, data: ByteArray) {
        pool.execute { ParcelFileDescriptor.AutoCloseOutputStream(w).use { pump(it, data) } }
    }

    private fun pump(out: FileOutputStream, data: ByteArray) {
        val ch = out.channel
        val moved = AtomicLong(SystemClock.elapsedRealtime())
        val done = AtomicBoolean(false)
        // A blocked pipe write has no timeout of its own: closing the channel wakes it with an
        // AsynchronousCloseException, which the catch below treats as a dead receiver.
        val watchdog = object : Runnable {
            override fun run() {
                if (done.get()) return
                if (SystemClock.elapsedRealtime() - moved.get() < STALL_MS) {
                    App.main.postDelayed(this, CHECK_MS)
                    return
                }
                warn("share write timeout")
                runSafely { ch.close() }
            }
        }
        App.main.postDelayed(watchdog, CHECK_MS)
        try {
            val buf = ByteBuffer.wrap(data)
            while (buf.hasRemaining()) if (ch.write(buf) > 0) moved.set(SystemClock.elapsedRealtime())
        } catch (e: IOException) {
            warn("share write", e) // receiver gone or stalled: harmless, debug builds say which
        } finally {
            done.set(true)
            App.main.removeCallbacks(watchdog)
            runSafely { ch.close() }
        }
    }
}
