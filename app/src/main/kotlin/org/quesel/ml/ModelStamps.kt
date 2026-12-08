package org.quesel.ml

import java.io.File
import java.security.MessageDigest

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
        if (!stampOf(f).exists()) {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return true
            check(f, sha256)
            if (!f.exists()) return false
        }
        return runCatching { stampOf(f).readText().trim() }.getOrNull().equals(sha256, true)
    }

    fun stamp(f: File, sha256: String) = stampOf(f).writeText(sha256)

    /** Hashes each existing, unstamped file once: a match is stamped, a mismatch deleted so it is downloaded again. */
    fun verify(files: List<Pair<File, String>>) {
        for ((f, sha) in files) check(f, sha)
    }

    /** One file at a time, so a loader asking for a file waits for its check instead of hashing it twice. */
    @Synchronized
    private fun check(f: File, sha: String) {
        if (!f.exists() || stampOf(f).exists()) return
        val got = runCatching { sha256(f) }.getOrNull() ?: return
        if (got.equals(sha, true)) stamp(f, sha) else { Runtime.unloadAll(); f.delete() }
    }

    private fun stampOf(f: File) = File(f.path + ".sha256")

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
