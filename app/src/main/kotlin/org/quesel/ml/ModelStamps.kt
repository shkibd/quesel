package org.quesel.ml

import org.quesel.Sha256
import java.io.File

/**
 * Records which catalogue version an installed model file is. A verified download leaves a
 * `<name>.sha256` stamp next to the file; an app update that changes a file's hash under the
 * same name then sees a stale stamp, and the file is downloaded again instead of being kept.
 */
object ModelStamps {
    /**
     * Whether [f] is the file pinned with [sha256]. A file from before stamps existed is hashed
     * here first when asked off the main thread (where models are loaded), so it is never used
     * before it was checked; on the main thread (install state shown in the UI) it counts until
     * [verify] has hashed it.
     */
    fun current(f: File, sha256: String): Boolean {
        if (!f.exists()) return false
        var deleted = false
        if (!stampOf(f).exists()) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return true
            deleted = check(f, sha256)
        }
        // Outside the ModelStamps monitor: Runtime.unloadAll takes the Runtime monitor, and a
        // loader inside Runtime must be able to take this one (that order deadlocked).
        if (deleted) { Runtime.unloadAll(); Models.invalidate() }
        if (!f.exists()) return false
        return runCatching { stampOf(f).readText().trim() }.getOrNull().equals(sha256, true)
    }

    fun stamp(f: File, sha256: String) = stampOf(f).writeText(sha256)

    /** Hashes each existing, unstamped file once: a match is stamped, a mismatch deleted so it is downloaded again. */
    fun verify(files: List<Pair<File, String>>) {
        var deleted = false
        for ((f, sha) in files) deleted = check(f, sha) || deleted
        if (deleted) { Runtime.unloadAll(); Models.invalidate() }
    }

    /**
     * One file at a time, so a loader asking for a file waits for its check instead of hashing it
     * twice. Returns true when the file was deleted as stale; the caller unloads afterwards.
     */
    @Synchronized
    private fun check(f: File, sha: String): Boolean {
        if (!f.exists() || stampOf(f).exists()) return false
        // An unreadable file stays unstamped and is checked again at the next start.
        val got = runCatching { Sha256.of(f) }.getOrNull() ?: return false
        if (got.equals(sha, true)) { stamp(f, sha); return false }
        f.delete()
        return true
    }

    private fun stampOf(f: File) = File(f.path + ".sha256")
}
