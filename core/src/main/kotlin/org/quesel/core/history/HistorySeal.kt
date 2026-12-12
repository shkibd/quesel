package org.quesel.core.history

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The at-rest format of the search history: AES-256-GCM under a data key that the app keeps only
 * wrapped by the Android Keystore. Every line and every thumbnail has its own random nonce, so
 * lines can still be appended, dropped and rewritten one by one.
 *
 * - A line is [LINE_PREFIX] + base64(nonce + ciphertext + tag); lines from before encryption are
 *   plain JSON and start with `{`.
 * - A thumbnail file is [FILE_MAGIC] + nonce + ciphertext + tag, bound to its file name, so a
 *   thumbnail cannot be passed off as another entry's.
 *
 * A wrong key or any changed byte makes [openLine]/[openFile] return null: the caller skips that
 * line or picture, as it skips a line that does not parse.
 */
class HistorySeal(key: ByteArray) {
    // SecretKeySpec keeps its own copy, so no second copy is made here; the caller wipes [key].
    private val key = run {
        require(key.size == KEY_BYTES) { "history key must be 256 bits" }
        SecretKeySpec(key, "AES")
    }

    fun sealLine(plain: String): String =
        LINE_PREFIX + Base64.getEncoder().encodeToString(seal(plain.toByteArray(Charsets.UTF_8), LINE_AAD))

    fun openLine(line: String): String? {
        if (!line.startsWith(LINE_PREFIX)) return null
        val raw = try { Base64.getDecoder().decode(line.substring(LINE_PREFIX.length).trim()) } catch (_: IllegalArgumentException) { return null }
        return open(raw, 0, LINE_AAD)?.toString(Charsets.UTF_8)
    }

    fun sealFile(name: String, bytes: ByteArray): ByteArray = FILE_MAGIC + seal(bytes, fileAad(name))

    fun openFile(name: String, bytes: ByteArray): ByteArray? =
        if (!isSealedFile(bytes)) null else open(bytes, FILE_MAGIC.size, fileAad(name))

    private fun seal(plain: ByteArray, aad: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce)); updateAAD(aad) }
        return nonce + c.doFinal(plain)
    }

    private fun open(raw: ByteArray, at: Int, aad: ByteArray): ByteArray? {
        if (raw.size - at < NONCE_BYTES + TAG_BITS / 8) return null
        return try {
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, raw, at, NONCE_BYTES))
            c.updateAAD(aad)
            c.doFinal(raw, at + NONCE_BYTES, raw.size - at - NONCE_BYTES)
        } catch (_: GeneralSecurityException) {
            null // wrong key or a changed byte: the caller skips this line or picture
        }
    }

    companion object {
        const val KEY_BYTES = 32
        const val LINE_PREFIX = "q1:"
        private val FILE_MAGIC = byteArrayOf('Q'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte(), 1)
        /** How many leading bytes [isSealedFile] needs to tell. */
        val FILE_MAGIC_SIZE get() = FILE_MAGIC.size
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private val LINE_AAD = "quesel-history-line".toByteArray()
        private fun fileAad(name: String) = "quesel-history-file:$name".toByteArray()
        private val random = SecureRandom()

        /** A fresh random data key. */
        fun newKey(): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)

        /**
         * A sealed line of any version (`q1:`, or a later build's `q2:`...): never mistaken for a
         * plain line from before encryption. Only [LINE_PREFIX] lines open here.
         */
        fun isSealedLine(line: String): Boolean {
            if (line.length < 3 || line[0] != 'q') return false
            var i = 1
            while (i < line.length && line[i] in '0'..'9') i++
            return i > 1 && i < line.length && line[i] == ':'
        }

        /** A sealed line this build cannot open (a later format): kept as it is on rewrites. */
        fun isForeignLine(line: String) = isSealedLine(line) && !line.startsWith(LINE_PREFIX)

        fun isSealedFile(bytes: ByteArray) =
            bytes.size >= FILE_MAGIC.size && (FILE_MAGIC.indices).all { bytes[it] == FILE_MAGIC[it] }
    }
}
