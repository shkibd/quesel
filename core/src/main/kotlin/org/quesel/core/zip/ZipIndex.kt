package org.quesel.core.zip

/** Where a ZIP's central directory lives, from its end-of-central-directory record. */
class ZipDirectory(val offset: Long, val size: Long)

/** The central-directory fields an HTTP range fetch of one entry's payload needs. */
class ZipEntry(val name: String, val method: Int, val compressedSize: Long, val localHeaderOffset: Long)

/**
 * Reads the parts of a ZIP archive that a range download of one entry needs: the end record, one
 * central-directory entry and its local header. Every offset and length comes from the archive
 * (fetched from a server), so all of them are bounds-checked: malformed or truncated input gives
 * null, never an index out of bounds. Pure JVM code so the cases can be tested without a network.
 */
object ZipIndex {
    /** Longest possible end record: 22 bytes plus a 65535-byte archive comment. */
    const val MAX_END_RECORD = 65_557

    private const val END_RECORD = 0x06054b50L
    private const val CENTRAL_ENTRY = 0x02014b50L
    private const val LOCAL_ENTRY = 0x04034b50L

    /**
     * Finds the end-of-central-directory record in [tail] (the last bytes of an archive of
     * [archiveSize] bytes) and returns the directory it points to. Null when there is no record,
     * it is truncated, or the directory lies outside the archive.
     */
    fun directory(tail: ByteArray, archiveSize: Long): ZipDirectory? {
        if (tail.size < 22 || archiveSize < tail.size) return null
        for (at in tail.size - 22 downTo 0) {
            if (le32(tail, at) != END_RECORD) continue
            // The comment must reach the end of the archive: a stray signature inside a comment
            // then does not pass for the record.
            val comment = le16(tail, at + 20)
            if (at + 22 + comment != tail.size) continue
            val size = le32(tail, at + 12)
            val offset = le32(tail, at + 16)
            if (size <= 0 || offset + size > archiveSize) return null
            return ZipDirectory(offset, size)
        }
        return null
    }

    /**
     * The first central-directory entry named [name] in [cd], or null when it is absent or [cd]
     * ends inside an entry. The signature is checked on every step, so junk is not walked.
     */
    fun entry(cd: ByteArray, name: String): ZipEntry? {
        // A ZIP name is UTF-8 bytes; [name] is UTF-16 chars, so compare the encoded bytes.
        val wanted = name.toByteArray(Charsets.UTF_8)
        var p = 0
        while (p + 46 <= cd.size) {
            if (le32(cd, p) != CENTRAL_ENTRY) return null
            val nameLen = le16(cd, p + 28)
            val extraLen = le16(cd, p + 30)
            val commentLen = le16(cd, p + 32)
            val nameEnd = p + 46 + nameLen
            if (nameEnd > cd.size) return null
            if (nameLen == wanted.size && sameBytes(cd, p + 46, wanted)) {
                return ZipEntry(name, le16(cd, p + 10), le32(cd, p + 20), le32(cd, p + 42))
            }
            val next = nameEnd + extraLen + commentLen
            if (next <= p || next > cd.size) return null
            p = next
        }
        return null
    }

    /**
     * The first byte of [entry]'s payload, from the 30-byte local header that starts at its
     * central-directory offset: null when the header is truncated, has the wrong signature, or
     * the payload lies outside an archive of [archiveSize] bytes.
     */
    fun dataOffset(localHeader: ByteArray, entry: ZipEntry, archiveSize: Long): Long? {
        if (localHeader.size < 30 || le32(localHeader, 0) != LOCAL_ENTRY) return null
        val data = entry.localHeaderOffset + 30 + le16(localHeader, 26) + le16(localHeader, 28)
        if (entry.localHeaderOffset < 0 || data > archiveSize) return null
        if (entry.compressedSize < 0 || data + entry.compressedSize > archiveSize) return null
        return data
    }

    /** Whether [wanted] is the run of bytes in [b] starting at [at]; the caller checked bounds. */
    private fun sameBytes(b: ByteArray, at: Int, wanted: ByteArray): Boolean {
        for (i in wanted.indices) if (b[at + i] != wanted[i]) return false
        return true
    }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, o: Int) = (le16(b, o) or (le16(b, o + 2) shl 16)).toLong() and 0xffff_ffffL
}
