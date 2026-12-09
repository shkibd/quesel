package org.quesel

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Lowercase SHA-256, the one implementation used by the model store and its stamps. The build
 * script and `net/Net.kt` keep their own copies: one is not Kotlin app code, the other is
 * Claude-owned, and both can call [of] once that is decided.
 */
object Sha256 {
    private const val HEX = "0123456789abcdef"

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xff
            append(HEX[v ushr 4]); append(HEX[v and 0x0f])
        }
    }

    fun of(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun of(vararg parts: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return hex(md.digest())
    }

    fun of(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        update(md, input)
        return hex(md.digest())
    }

    fun of(file: File): String = file.inputStream().use { of(it) }

    /** Feeds [input] into [md] until EOF. Returns the bytes read; does not close [input]. */
    fun update(md: MessageDigest, input: InputStream): Long {
        val buf = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return total
            md.update(buf, 0, n)
            total += n
        }
    }
}
