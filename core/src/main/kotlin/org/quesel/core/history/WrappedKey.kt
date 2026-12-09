package org.quesel.core.history

/**
 * The layout of the history's key file: [HistorySeal]'s data key, AES-GCM-wrapped by a Keystore
 * key. Version 1 is [MAGIC] + 12-byte nonce + wrapped key + 16-byte tag. Files written before
 * the header existed are the same without [MAGIC]; they are still read.
 *
 * The header tells a newer format (left alone, a later build reads it) from a damaged file (cut
 * off: its key is gone for good). Only the second may cost the user their history.
 */
object WrappedKey {
    const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    private const val VERSION = 1
    private val MAGIC = byteArrayOf('Q'.code.toByte(), 'H'.code.toByte(), 'K'.code.toByte(), VERSION.toByte())
    private const val BODY = NONCE_BYTES + HistorySeal.KEY_BYTES + TAG_BYTES

    sealed interface Layout {
        /** The nonce starts at [at]; the wrapped key and its tag fill the rest of the file. */
        class Readable(val at: Int) : Layout
        /** Written by a newer build: not readable here, but not damaged either. */
        object Newer : Layout
        /** Too short, too long or garbled: the data key cannot be recovered from it. */
        object Damaged : Layout
    }

    fun layout(file: ByteArray): Layout = when {
        file.size == MAGIC.size + BODY && file.startsWith(MAGIC) -> Layout.Readable(MAGIC.size)
        file.size == BODY -> Layout.Readable(0) // from before the header
        file.size >= MAGIC.size && file.startsWith(MAGIC, MAGIC.size - 1) && version(file) > VERSION -> Layout.Newer
        else -> Layout.Damaged
    }

    /** The file for a key wrapped with [nonce]; [wrapped] is the ciphertext with its tag. */
    fun encode(nonce: ByteArray, wrapped: ByteArray): ByteArray {
        require(nonce.size == NONCE_BYTES && wrapped.size == HistorySeal.KEY_BYTES + TAG_BYTES) { "unexpected wrapped key size" }
        return MAGIC + nonce + wrapped
    }

    /** Unsigned: versions 128 to 255 are newer too. */
    private fun version(file: ByteArray) = file[MAGIC.size - 1].toInt() and 0xFF

    private fun ByteArray.startsWith(prefix: ByteArray, n: Int = prefix.size) = (0 until n).all { this[it] == prefix[it] }
}
