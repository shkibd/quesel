package org.quesel.ml

import org.quesel.Sha256
import org.quesel.core.ml.StampCache
import org.quesel.runSafely
import java.io.File

/**
 * Records which catalogue version an installed model file is: a verified download leaves a
 * `<name>.sha256` stamp next to it, and a changed pin with a stale stamp downloads it again.
 */
object ModelStamps {
    private val cache = StampCache()

    /**
     * Whether [f] is the file pinned with [sha256]. An unstamped file is hashed first off the main
     * thread, so it is never used before it was checked; on the main thread it counts until
     * [verify] has hashed it.
     */
    fun current(f: File, sha256: String): Boolean {
        val stamp = stampOf(f)
        cache.lookup(f, stamp, sha256)?.let { return it }
        if (!f.exists()) { cache.invalidate(f.path); return false }
        if (!stamp.exists()) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return true
            val deleted = check(f, sha256)
            // Outside the ModelStamps monitor: Runtime.unloadAll takes the Runtime monitor, and a
            // loader inside Runtime must be able to take this one (that order deadlocked).
            if (deleted) { Runtime.unloadAll(); Models.invalidate() }
        }
        return cache.answer(f, stamp, sha256)
    }

    /** Replaces the stamp durably: a crash leaves the previous stamp, never half a hash. */
    @Synchronized
    fun stamp(f: File, sha256: String) {
        val stamp = stampOf(f)
        stamp.storeDurably(sha256.toByteArray())
        cache.invalidate(f.path)
    }

    /** Drops a cached answer before a file is deleted or replaced. */
    fun forget(f: File) = cache.invalidate(f.path)

    /** Hashes each existing, unstamped file once: a match is stamped, a mismatch deleted so it is downloaded again. */
    fun verify(files: List<Pair<File, String>>) {
        var deleted = false
        for ((f, sha) in files) deleted = check(f, sha) || deleted
        if (deleted) { Runtime.unloadAll(); Models.invalidate() }
    }

    /** One file at a time, so a loader asking for it waits for the check instead of hashing twice. */
    @Synchronized
    private fun check(f: File, sha: String): Boolean {
        if (!f.exists() || stampOf(f).exists()) return false
        // An unreadable file stays unstamped and is checked again at the next start.
        val got = runSafely { Sha256.of(f) }.getOrNull() ?: return false
        if (got.equals(sha, true)) { stamp(f, sha); return false }
        f.delete()
        cache.invalidate(f.path)
        return true
    }

    private fun stampOf(f: File) = File(f.path + ".sha256")
}
