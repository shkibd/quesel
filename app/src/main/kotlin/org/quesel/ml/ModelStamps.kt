package org.quesel.ml

import java.io.File
import java.security.MessageDigest

/**
 * Records which catalogue version an installed model file is. A verified download leaves a
 * `<name>.sha256` stamp next to the file; an app update that changes a file's hash under the
 * same name then sees a stale stamp, and the file is downloaded again instead of being kept.
 */
object ModelStamps {
    /** Whether [f] is the file pinned with [sha256]. Files from before stamps existed count until [verify] has hashed them. */
    fun current(f: File, sha256: String): Boolean {
        if (!f.exists()) return false
        val stamp = stampOf(f)
        return !stamp.exists() || runCatching { stamp.readText().trim() }.getOrNull().equals(sha256, true)
    }

    fun stamp(f: File, sha256: String) = stampOf(f).writeText(sha256)

    /** Hashes each existing, unstamped file once: a match is stamped, a mismatch deleted so it is downloaded again. */
    fun verify(files: List<Pair<File, String>>) {
        for ((f, sha) in files) {
            if (!f.exists() || stampOf(f).exists()) continue
            val got = runCatching { sha256(f) }.getOrNull() ?: continue
            if (got.equals(sha, true)) stamp(f, sha) else { Runtime.unloadAll(); f.delete() }
        }
    }

    private fun stampOf(f: File) = File(f.path + ".sha256")

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
