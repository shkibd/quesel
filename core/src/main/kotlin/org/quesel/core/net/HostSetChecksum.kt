package org.quesel.core.net

/**
 * CRC32 over a [HostSet]'s offset table and host bytes exactly as stored. Kept in its own file
 * because [HostSet] is at its line budget; the batched update turns one JNI call per host into
 * one per 1024 hosts.
 */
internal object HostSetChecksum {
    /** Offsets packed into one update call: 1024 offsets fill the 4 KB buffer exactly. */
    private const val BATCH = 1024

    fun compute(starts: IntArray, data: ByteArray): Int {
        val crc = java.util.zip.CRC32()
        val bytes = ByteArray(BATCH * Int.SIZE_BYTES)
        var index = 0
        while (index < starts.size) {
            val count = minOf(BATCH, starts.size - index)
            for (k in 0 until count) {
                val offset = starts[index + k]
                val p = k * Int.SIZE_BYTES
                bytes[p] = (offset ushr 24).toByte()
                bytes[p + 1] = (offset ushr 16).toByte()
                bytes[p + 2] = (offset ushr 8).toByte()
                bytes[p + 3] = offset.toByte()
            }
            // Updating a slice is the same byte stream as one four-byte update per offset.
            crc.update(bytes, 0, count * Int.SIZE_BYTES)
            index += count
        }
        crc.update(data)
        return crc.value.toInt()
    }
}
