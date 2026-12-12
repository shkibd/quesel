package org.quesel.capture

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import org.quesel.App
import org.quesel.idlePool
import org.quesel.runSafely
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Writes a shared image to the receiving app's pipe. At most four pipes are open at once, so a
 * receiver that opens many and never reads cannot exhaust the process. Two writers at most, each
 * with a deadline, so a stalled receiver cannot pin the shared disk/network pool.
 */
internal object SharePipe {
    private val pool = idlePool("quesel-share", 2, idleSeconds = 60)
    private const val MAX_OPEN = 4
    private val permits = Semaphore(MAX_OPEN)
    /** Give up when the receiver has accepted nothing for this long. */
    private const val STALL_MS = 30_000L
    private const val CHECK_MS = 5_000L

    /**
     * Creates a pipe for [data] and schedules the write; the caller owns the returned read end.
     * A share over the open-pipe bound, or one whose writer cannot start, gets
     * [FileNotFoundException] and no read end. A permit is released when the write finishes or
     * fails.
     */
    fun open(data: ByteArray): ParcelFileDescriptor {
        if (!permits.tryAcquire()) throw FileNotFoundException("too many open shares")
        val p = try {
            ParcelFileDescriptor.createPipe()
        } catch (e: Exception) {
            permits.release()
            throw e
        }
        val scheduled = try {
            pool.execute {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(p[1]).use { pump(it, data) }
                } finally {
                    permits.release()
                    // AutoCloseOutputStream already closed it on the normal path; closing again
                    // after a failed wrap is harmless and is the only close in that case.
                    runSafely { p[1].close() }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false // the pool is shut down: this share cannot be served
        }
        if (!scheduled) {
            permits.release()
            // No writer will run, so close both ends; a close failure here leaves nothing to free.
            runSafely { p[0].close() }
            runSafely { p[1].close() }
            throw FileNotFoundException("share unavailable")
        }
        return p[0]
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
                // Wake the blocked write from App.io: the share pool can have both threads
                // blocked on stalled pipes, so a close queued there would never run.
                runSafely { App.io.execute { runSafely { ch.close() } } }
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
